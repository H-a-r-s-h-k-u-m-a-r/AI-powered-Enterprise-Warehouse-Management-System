import asyncio
import hmac
import json
import logging
import os
import re
from contextlib import asynccontextmanager
from typing import Awaitable, Callable, TypedDict

import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from langchain_core.prompts import ChatPromptTemplate
from langgraph.graph import END, START, StateGraph
from langsmith import tracing_context
from pydantic import ValidationError

from .contracts import Plan, PlanInput, PlanResult, ProviderDecision
from .routing import classify
from .support import Assessment, AssessmentInput, ASSESSMENT_PROMPT, validate_assessment
from .recovery import RecoveryInput, RecoveryProposal, PROMPT as RECOVERY_PROMPT, validate_proposal
from . import prediction, optimization
from .sqlworkbench import (
    Draft, EXPLANATION_PROMPT, Explanation, ExplanationInput, ProposalInput,
    SqlInput, UnsupportedSql, parse_select, proposal_instructions,
)

PROMPT_VERSION = "warehouse-intent-v1"
FLASH_LITE = "gemini-3.1-flash-lite"
PROVIDER_REJECTIONS = {
    400: "PROVIDER_REQUEST_REJECTED",
    401: "PROVIDER_AUTH_REJECTED",
    403: "PROVIDER_AUTH_REJECTED",
    404: "PROVIDER_MODEL_UNAVAILABLE",
}
PROMPT = ChatPromptTemplate.from_messages([
    ("system", "Classify the static WarehouseOS intent vocabulary. Return only the given intent and tool as structured JSON. "
               "These enum signals are the complete context. Never infer warehouse facts. This operation executes no tools."),
    ("human", "{signals}"),
])


class ProviderError(Exception):
    def __init__(self, code: str, status: int):
        self.code = code
        self.status = status


class Gemini:
    def __init__(self, key: str, model: str, transport: httpx.AsyncBaseTransport | None = None):
        if not re.fullmatch(r"gemini-[a-z0-9][a-z0-9.-]{0,72}", model):
            raise ValueError("Use a Gemini Developer API model code such as gemini-3.1-flash-lite")
        self.key = key
        self.model = model
        self.client = httpx.AsyncClient(
            timeout=httpx.Timeout(10.0, connect=2.0),
            limits=httpx.Limits(max_connections=8, max_keepalive_connections=4, keepalive_expiry=30.0),
            follow_redirects=False,
            trust_env=False,
            transport=transport,
        )

    async def aclose(self) -> None:
        await self.client.aclose()

    async def __call__(self, decision: ProviderDecision) -> tuple[ProviderDecision, str, int | None, int | None]:
        messages = PROMPT.format_messages(signals=decision.model_dump_json())
        text, input_count, output_count = await self.structured(messages[0].content, messages[1].content, ProviderDecision)
        try:
            return ProviderDecision.model_validate_json(text), self.model, input_count, output_count
        except ValidationError:
            raise ProviderError("PROVIDER_INVALID_OUTPUT", 502) from None

    async def structured(self, system, prompt, contract, max_tokens=256):
        target = f"https://generativelanguage.googleapis.com/v1beta/models/{self.model}:generateContent"
        generation = {
            "maxOutputTokens": max_tokens,
            "responseMimeType": "application/json",
            "responseJsonSchema": contract.model_json_schema(),
        }
        if self.model == FLASH_LITE:
            generation["thinkingConfig"] = {"thinkingLevel": "MINIMAL"}
        payload = {
            "systemInstruction": {"parts": [{"text": system}]},
            "contents": [{"role": "user", "parts": [{"text": prompt}]}],
            "generationConfig": generation,
        }
        try:
            async with self.client.stream("POST", target, headers={"x-goog-api-key": self.key}, json=payload) as response:
                if response.status_code == 429:
                    raise ProviderError("PROVIDER_RATE_LIMIT", 429)
                if response.status_code != 200:
                    raise ProviderError(PROVIDER_REJECTIONS.get(response.status_code, "PROVIDER_UNAVAILABLE"), 502)
                body = bytearray()
                async for part in response.aiter_bytes():
                    body.extend(part)
                    if len(body) > 16384:
                        raise ProviderError("PROVIDER_OUTPUT_LIMIT", 502)
        except httpx.TimeoutException:
            raise ProviderError("PROVIDER_TIMEOUT", 504) from None
        except httpx.HTTPError:
            raise ProviderError("PROVIDER_UNAVAILABLE", 502) from None
        try:
            document = json.loads(body)
            candidates = document["candidates"]
            if not isinstance(candidates, list) or len(candidates) != 1:
                raise ValueError("expected one candidate")
            candidate = candidates[0]
            if candidate.get("finishReason") not in (None, "STOP"):
                raise ValueError("incomplete generation")
            parts = candidate["content"]["parts"]
            if not isinstance(parts, list) or not all(isinstance(part, dict) for part in parts):
                raise ValueError("invalid candidate parts")
            text = "".join(part["text"] for part in parts if not part.get("thought") and "text" in part)
            usage = document.get("usageMetadata", {})
            counts = (usage.get("promptTokenCount"), usage.get("candidatesTokenCount"))
            if any(count is not None and (type(count) is not int or not 0 <= count <= 1_000_000) for count in counts):
                raise ValueError("invalid usage counts")
            return text, *counts
        except (ValueError, KeyError, TypeError, AttributeError):
            raise ProviderError("PROVIDER_INVALID_OUTPUT", 502) from None


Provider = Callable[[ProviderDecision], Awaitable[tuple[ProviderDecision, str, int | None, int | None]]]


class State(TypedDict, total=False):
    request: PlanInput
    draft: Plan
    result: PlanResult


def graph(provider: Provider | None):
    pipeline = StateGraph(State)

    def route(state: State):
        return {"draft": classify(state["request"])}

    async def validate_and_record(state: State):
        plan = state["draft"]
        if state["request"].provider == "LOCAL" or plan.intent in ("REFUSE", "CLARIFY"):
            return {"result": PlanResult(plan=plan, provider="LOCAL")}
        if provider is None:
            raise ProviderError("PROVIDER_UNCONFIGURED", 503)
        permitted = ProviderDecision(intent=plan.intent, tool=plan.tool.tool if plan.tool else None)
        actual, model, input_tokens, output_tokens = await provider(permitted)
        if actual != permitted:
            raise ProviderError("PROVIDER_UNAPPROVED_SELECTION", 502)
        return {"result": PlanResult(plan=plan, provider="GEMINI", model=model,
                                     input_tokens=input_tokens, output_tokens=output_tokens)}

    pipeline.add_node("route", route)
    pipeline.add_node("validate_and_record", validate_and_record)
    pipeline.add_edge(START, "route")
    pipeline.add_edge("route", "validate_and_record")
    pipeline.add_edge("validate_and_record", END)
    return pipeline.compile()


def create_app(secret: str = "", provider: Provider | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        try:
            yield
        finally:
            if isinstance(provider, Gemini):
                await provider.aclose()

    app = FastAPI(title="WarehouseOS intent service", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    pipeline = graph(provider)
    configured = bool(re.fullmatch(r"[A-Za-z0-9_.~-]{32,180}", secret))

    def can_access(request: Request) -> bool:
        authorization = request.headers.get("authorization", "")
        return configured and authorization.isascii() and hmac.compare_digest(authorization, f"Bearer {secret}")

    async def parse_request(request: Request, contract, body_limit=8192):
        if not can_access(request):
            raise ProviderError("INTERNAL_AUTH_REQUIRED", 401)
        data = bytearray()
        async for chunk in request.stream():
            data.extend(chunk)
            if len(data) > body_limit:
                raise ProviderError("BODY_LIMIT", 413)
        return contract.model_validate_json(data)

    @app.get("/internal/health")
    async def health(request: Request):
        if not can_access(request):
            return JSONResponse({"code": "INTERNAL_AUTH_REQUIRED"}, status_code=401)
        return {"status": "UP", "external_available": provider is not None, "prompt": PROMPT_VERSION}

    @app.post("/internal/plan")
    async def plan(request: Request):
        if not can_access(request):
            return JSONResponse({"code": "INTERNAL_AUTH_REQUIRED"}, status_code=401)
        data = bytearray()
        async for chunk in request.stream():
            data.extend(chunk)
            if len(data) > 8192:
                return JSONResponse({"code": "BODY_LIMIT"}, status_code=413)
        try:
            parsed = PlanInput.model_validate_json(data)
        except ValidationError:
            return JSONResponse({"code": "INVALID_PLAN_INPUT"}, status_code=422)
        try:
            with tracing_context(enabled=False):
                deadline = 12.0 if parsed.provider == "GEMINI" else 8.0
                async with asyncio.timeout(deadline):
                    result = await pipeline.ainvoke({"request": parsed}, {"recursion_limit": 5})
            return result["result"].model_dump(mode="json")
        except TimeoutError:
            return JSONResponse({"code": "PROVIDER_TIMEOUT"}, status_code=504)
        except ProviderError as failure:
            return JSONResponse({"code": failure.code}, status_code=failure.status)
        except ValidationError:
            return JSONResponse({"code": "PROVIDER_INVALID_OUTPUT"}, status_code=502)

    @app.post("/internal/sql/validate")
    async def validate_sql(request: Request):
        try:
            item = await parse_request(request, SqlInput)
            return parse_select(item.sql).model_dump(mode="json")
        except ProviderError as failure:
            return JSONResponse({"code": failure.code}, status_code=failure.status)
        except (ValidationError, UnsupportedSql):
            return JSONResponse({"code": "SQL_UNSUPPORTED"}, status_code=422)

    @app.post("/internal/sql/propose")
    async def propose_sql(request: Request):
        return await sql_provider(request, ProposalInput, Draft, proposal_instructions)

    @app.post("/internal/sql/explain")
    async def explain_sql(request: Request):
        return await sql_provider(request, ExplanationInput, Explanation, lambda _: EXPLANATION_PROMPT)

    @app.post("/internal/support/assess")
    async def assess_incident(request: Request):
        return await sql_provider(request, AssessmentInput, Assessment, lambda _: ASSESSMENT_PROMPT, validate_assessment)

    @app.post("/internal/recovery/suggest")
    async def suggest_recovery(request: Request):
        return await sql_provider(request, RecoveryInput, RecoveryProposal, lambda _: RECOVERY_PROMPT, validate_proposal)

    analytics = {
        "synthetic": (prediction.SyntheticInput, prediction.synthetic),
        "forecast": (prediction.ForecastInput, prediction.forecast),
        "train-wave": (optimization.WaveTraining, optimization.train_wave),
        "wave": (optimization.WaveInput, optimization.wave),
        "inventory": (optimization.InventoryInput, optimization.inventory),
        "shipment": (optimization.ShipmentInput, optimization.shipment),
        "monitor": (optimization.MonitorInput, optimization.anomalies),
        "labor": (optimization.LaborInput, optimization.optimize),
    }

    @app.post("/internal/prediction/explain")
    async def explain_prediction(request: Request):
        return await sql_provider(request, prediction.ExplanationInput, prediction.Explanation,
                                  lambda _: prediction.EXPLANATION_PROMPT, prediction.validate_explanation)

    @app.post("/internal/prediction/{operation}")
    async def run_analytics(operation: str, request: Request):
        if not can_access(request):
            return JSONResponse({"code": "INTERNAL_AUTH_REQUIRED"}, status_code=401)
        if operation not in analytics:
            return JSONResponse({"code": "UNKNOWN_ANALYTICS_OPERATION"}, status_code=404)
        contract, execute = analytics[operation]
        try:
            item = await parse_request(request, contract, body_limit=196608 if operation == "train-wave" else 32768)
            return execute(item)
        except ProviderError as failure:
            return JSONResponse({"code": failure.code}, status_code=failure.status)
        except (ValidationError, OverflowError):
            return JSONResponse({"code": "INVALID_PREDICTION_INPUT"}, status_code=422)

    async def sql_provider(request: Request, input_contract, output_contract, instructions, validate=None):
        try:
            item = await parse_request(request, input_contract)
            if not isinstance(provider, Gemini):
                raise ProviderError("PROVIDER_UNCONFIGURED", 503)
            with tracing_context(enabled=False):
                async with asyncio.timeout(12):
                    text, _, _ = await provider.structured(instructions(item), item.model_dump_json(), output_contract, max_tokens=512)
                    draft = output_contract.model_validate_json(text)
                    if validate is not None:
                        draft = validate(item, draft)
                    return {"draft": draft.model_dump(mode="json"), "model": provider.model}
        except TimeoutError:
            return JSONResponse({"code": "PROVIDER_TIMEOUT"}, status_code=504)
        except ProviderError as failure:
            return JSONResponse({"code": failure.code}, status_code=failure.status)
        except ValidationError:
            if validate is not None:
                logging.getLogger("uvicorn.error").warning("Structured provider response failed schema validation.")
            return JSONResponse({"code": "PROVIDER_INVALID_OUTPUT"}, status_code=502)
        except ValueError:
            if validate is not None:
                logging.getLogger("uvicorn.error").warning("Structured provider response failed evidence validation.")
            return JSONResponse({"code": "PROVIDER_INVALID_OUTPUT"}, status_code=502)

    return app


def app_factory() -> FastAPI:
    key = os.environ.get("WAREHOUSE_COPILOT_GEMINI_KEY", "")
    model = os.environ.get("WAREHOUSE_COPILOT_GEMINI_MODEL", "")
    provider = Gemini(key, model) if key and model and os.environ.get("WAREHOUSE_COPILOT_GEMINI_ENABLED") == "true" else None
    return create_app(os.environ.get("WAREHOUSE_COPILOT_INTERNAL_TOKEN", ""), provider)
