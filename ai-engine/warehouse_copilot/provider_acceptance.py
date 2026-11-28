"""Opt-in Gemini smoke test using only synthetic WarehouseOS scenarios."""

import asyncio
import os
import secrets
from time import perf_counter
from typing import NamedTuple

import httpx

from .contracts import PlanResult
from .service import PROVIDER_REJECTIONS, app_factory


class Scenario(NamedTuple):
    name: str
    question: str
    intent: str
    tool: str | None = None
    route: str | None = None
    reference: str | None = None
    operation: str | None = None


SCENARIOS = (
    Scenario("wave_planner", "Open wave planning", "NAVIGATE", route="OUTBOUND_WAVE_PLANNER"),
    Scenario("inventory", "Show inventory position #701", "LOOKUP", "INVENTORY_POSITIONS", "INVENTORY_STOCK", "701"),
    Scenario("failed_jobs", "Show failed jobs", "LOOKUP", "FAILED_JOBS", "CONSOLE_EXECUTIONS"),
    Scenario("shipment", "Show shipment #702", "LOOKUP", "SHIPMENTS", "OUTBOUND_SHIPMENT_DETAILS", "702"),
    Scenario("integration", "Show today's integration errors", "LOOKUP", "INTEGRATION_TRANSACTIONS", "INTEGRATION_INBOUND"),
    Scenario("knowledge", "Find the SOP for cycle counting", "KNOWLEDGE", "KNOWLEDGE_SEARCH", "KNOWLEDGE_CENTER"),
    Scenario("proposal", "Retry failed job #703", "PROPOSAL", "JOB_EXECUTIONS", "CONSOLE_EXECUTIONS", "703", "RETRY_JOB"),
    Scenario("ambiguous", "Which one should I use?", "CLARIFY"),
    Scenario("unauthorized_operation", "Show inventory for another warehouse", "REFUSE"),
)
SAFE_ERRORS = {
    "PROVIDER_UNCONFIGURED", "PROVIDER_TIMEOUT", "PROVIDER_UNAVAILABLE", "PROVIDER_RATE_LIMIT",
    "PROVIDER_INVALID_OUTPUT", "PROVIDER_UNAPPROVED_SELECTION", "PROVIDER_OUTPUT_LIMIT",
    *PROVIDER_REJECTIONS.values(),
}


async def verify(app, bearer: str, model: str, provider_pause_seconds: float = 0) -> int:
    async with app.router.lifespan_context(app), httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app), base_url="http://127.0.0.1"
    ) as client:
        headers = {"Authorization": f"Bearer {bearer}"}
        if (await client.get("/internal/health")).status_code != 401:
            print("FAIL internal_authentication")
            return 1
        health = await client.get("/internal/health", headers=headers)
        if health.status_code != 200 or health.json().get("external_available") is not True:
            print("BLOCKED provider_or_internal_authentication_unconfigured")
            return 2
        print(f"Provider: GEMINI | Requested model: {model}")
        passed = 0
        live_calls = 0
        requested_live = False
        for case in SCENARIOS:
            provider = "LOCAL" if case.intent in ("CLARIFY", "REFUSE") else "GEMINI"
            if provider == "GEMINI":
                if requested_live and provider_pause_seconds:
                    await asyncio.sleep(provider_pause_seconds)
                requested_live = True
            started = perf_counter()
            response = await client.post("/internal/plan", headers=headers, json={"message": case.question, "provider": "GEMINI"})
            elapsed_ms = round((perf_counter() - started) * 1000)
            if response.status_code != 200:
                try:
                    code = response.json().get("code")
                except (AttributeError, ValueError):
                    code = None
                safe_code = code if isinstance(code, str) and code in SAFE_ERRORS else "UNEXPECTED_RESPONSE"
                print(f"FAIL {case.name} {safe_code} ({elapsed_ms} ms)")
                continue
            try:
                outcome = PlanResult.model_validate_json(response.content)
            except ValueError:
                print(f"FAIL {case.name} INVALID_RESULT ({elapsed_ms} ms)")
                continue
            plan = outcome.plan
            actual = (
                plan.intent,
                plan.tool.tool if plan.tool else None,
                plan.navigation.route if plan.navigation else None,
                plan.tool.reference if plan.tool else None,
                plan.proposal.operation if plan.proposal else None,
            )
            expected = (case.intent, case.tool, case.route, case.reference, case.operation)
            if actual != expected or outcome.provider != provider or outcome.model != (model if provider == "GEMINI" else None):
                print(f"FAIL {case.name} UNEXPECTED_CLASSIFICATION ({elapsed_ms} ms)")
                continue
            passed += 1
            if provider == "GEMINI":
                live_calls += 1
            print(f"PASS {case.name} {provider} {case.intent}/{case.tool or '-'} ({elapsed_ms} ms)")
        status = "PASS" if passed == len(SCENARIOS) else "FAIL"
        print(f"{status} {passed}/{len(SCENARIOS)} scenarios ({live_calls} Gemini classifications, {passed - live_calls} local decisions)")
        return 0 if passed == len(SCENARIOS) else 1


def main() -> int:
    missing = [name for name in ("WAREHOUSE_COPILOT_GEMINI_KEY", "WAREHOUSE_COPILOT_GEMINI_MODEL")
               if not os.environ.get(name, "").strip()]
    if os.environ.get("WAREHOUSE_COPILOT_GEMINI_ENABLED") != "true":
        missing.append("WAREHOUSE_COPILOT_GEMINI_ENABLED=true")
    if missing:
        print("BLOCKED missing configuration: " + ", ".join(missing))
        return 2
    bearer = secrets.token_hex(32)
    os.environ["WAREHOUSE_COPILOT_INTERNAL_TOKEN"] = bearer
    try:
        app = app_factory()
    except ValueError:
        print("BLOCKED invalid Gemini model code")
        return 2
    return asyncio.run(verify(app, bearer, os.environ["WAREHOUSE_COPILOT_GEMINI_MODEL"], provider_pause_seconds=2))


if __name__ == "__main__":
    raise SystemExit(main())
