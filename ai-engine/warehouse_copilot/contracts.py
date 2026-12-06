from enum import StrEnum
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator


class Tool(StrEnum):
    OUTBOUND_ORDERS = "OUTBOUND_ORDERS"
    INVENTORY_POSITIONS = "INVENTORY_POSITIONS"
    WAVE_PROGRESS = "WAVE_PROGRESS"
    REPLENISHMENT = "REPLENISHMENT"
    PICK_TASKS = "PICK_TASKS"
    CARTONS = "CARTONS"
    SHIPMENTS = "SHIPMENTS"
    LOADS = "LOADS"
    FAILED_JOBS = "FAILED_JOBS"
    JOB_EXECUTIONS = "JOB_EXECUTIONS"
    INTEGRATION_TRANSACTIONS = "INTEGRATION_TRANSACTIONS"
    DELIVERY_ATTEMPTS = "DELIVERY_ATTEMPTS"
    WAREHOUSE_HEALTH = "WAREHOUSE_HEALTH"
    OPERATIONAL_ALERTS = "OPERATIONAL_ALERTS"
    KNOWLEDGE_SEARCH = "KNOWLEDGE_SEARCH"
    INVENTORY_DISCREPANCIES = "INVENTORY_DISCREPANCIES"
    EXECUTION_FINDINGS = "EXECUTION_FINDINGS"
    SHIPPING_FINDINGS = "SHIPPING_FINDINGS"
    WORKBENCH_METADATA = "WORKBENCH_METADATA"
    WORKBENCH_TEMPLATES = "WORKBENCH_TEMPLATES"
    SUPPORT_INCIDENTS = "SUPPORT_INCIDENTS"
    SUPPORT_FINDINGS = "SUPPORT_FINDINGS"
    SUPPORT_RUNBOOKS = "SUPPORT_RUNBOOKS"
    SUPPORT_KNOWN_ERRORS = "SUPPORT_KNOWN_ERRORS"
    RECOVERY_STATUS = "RECOVERY_STATUS"
    RECOVERY_REQUIREMENTS = "RECOVERY_REQUIREMENTS"
    DEMAND_FORECASTS = "DEMAND_FORECASTS"
    AUTOMATION_STATUS = "AUTOMATION_STATUS"
    AUTOMATION_PENDING = "AUTOMATION_PENDING"
    AUTOMATION_HEARTBEATS = "AUTOMATION_HEARTBEATS"
    AUTOMATION_EXCEPTIONS = "AUTOMATION_EXCEPTIONS"
    AUTOMATION_MISSING_ACKS = "AUTOMATION_MISSING_ACKS"
    INVENTORY_RISKS = "INVENTORY_RISKS"
    WAVE_ESTIMATES = "WAVE_ESTIMATES"
    SHIPMENT_RISKS = "SHIPMENT_RISKS"
    OPERATIONAL_ANOMALIES = "OPERATIONAL_ANOMALIES"
    OPTIMIZATION_SCENARIOS = "OPTIMIZATION_SCENARIOS"
    MODEL_LIMITATIONS = "MODEL_LIMITATIONS"
    MAINTENANCE_STATUS = "MAINTENANCE_STATUS"
    OPERATIONS_CONFIGURATION = "OPERATIONS_CONFIGURATION"
    BUSINESS_POLICY_HISTORY = "BUSINESS_POLICY_HISTORY"
    INSTANCE_OPERATIONS_HEALTH = "INSTANCE_OPERATIONS_HEALTH"


class Route(StrEnum):
    OUTBOUND_WAVE_PLANNER = "OUTBOUND_WAVE_PLANNER"
    OUTBOUND_ORDER_PLANNER = "OUTBOUND_ORDER_PLANNER"
    INVENTORY_STOCK = "INVENTORY_STOCK"
    INVENTORY_RECONCILIATION = "INVENTORY_RECONCILIATION"
    WAVE_EXECUTION_MONITOR = "WAVE_EXECUTION_MONITOR"
    EXECUTION_PICKING_WORKBENCH = "EXECUTION_PICKING_WORKBENCH"
    OUTBOUND_SHIPMENT_DETAILS = "OUTBOUND_SHIPMENT_DETAILS"
    OUTBOUND_LOAD_DETAILS = "OUTBOUND_LOAD_DETAILS"
    CONSOLE_EXECUTIONS = "CONSOLE_EXECUTIONS"
    CONSOLE_HEALTH_RESULTS = "CONSOLE_HEALTH_RESULTS"
    CONSOLE_ALERTS = "CONSOLE_ALERTS"
    INTEGRATION_INBOUND = "INTEGRATION_INBOUND"
    INTEGRATION_DELIVERIES = "INTEGRATION_DELIVERIES"
    RF_PICKING = "RF_PICKING"
    RF_LOADING = "RF_LOADING"
    KNOWLEDGE_CENTER = "KNOWLEDGE_CENTER"
    AI_SQL_WORKBENCH = "AI_SQL_WORKBENCH"
    AI_SUPPORT_ENGINEER = "AI_SUPPORT_ENGINEER"
    SUPPORT_INCIDENT_CREATE = "SUPPORT_INCIDENT_CREATE"
    SUPPORT_INVESTIGATE = "SUPPORT_INVESTIGATE"
    SUPPORT_KNOWLEDGE = "SUPPORT_KNOWLEDGE"
    RECOVERY_CONTROL_CENTER = "RECOVERY_CONTROL_CENTER"
    RECOVERY_APPROVALS = "RECOVERY_APPROVALS"
    AI_INTELLIGENCE = "AI_INTELLIGENCE"
    INTELLIGENCE_LABOR = "INTELLIGENCE_LABOR"
    INTELLIGENCE_MODELS = "INTELLIGENCE_MODELS"
    AUTOMATION_CONSOLE = "AUTOMATION_CONSOLE"
    AUTOMATION_EXCEPTIONS = "AUTOMATION_EXCEPTIONS"
    DATABASE_EXPLORER = "DATABASE_EXPLORER"
    CONSOLE_MAINTENANCE = "CONSOLE_MAINTENANCE"
    ADMINISTRATION_SETTINGS = "ADMINISTRATION_SETTINGS"
    ADMINISTRATION_POLICIES = "ADMINISTRATION_POLICIES"
    ADMINISTRATION_HEALTH = "ADMINISTRATION_HEALTH"


class Action(StrEnum):
    RELEASE_WAVE = "RELEASE_WAVE"
    RETRY_JOB = "RETRY_JOB"
    REPLAY_MESSAGE = "REPLAY_MESSAGE"
    ADJUST_INVENTORY = "ADJUST_INVENTORY"
    CANCEL_SHIPMENT = "CANCEL_SHIPMENT"


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


Reference = Annotated[str, StringConstraints(pattern=r"^[1-9][0-9]{0,17}$")]
Code = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,59}$")]
Intent = Literal["LOOKUP", "NAVIGATE", "KNOWLEDGE", "PROPOSAL", "CLARIFY", "REFUSE"]
TimeRange = Literal["TODAY"]


class PlanInput(StrictModel):
    message: Annotated[str, StringConstraints(min_length=1, max_length=1200)]
    route: Route | None = None
    reference: Reference | None = None
    provider: Literal["LOCAL", "GEMINI"] = "LOCAL"
    insight: bool = False
    context_code: Code | None = None


class ToolCall(StrictModel):
    tool: Tool
    reference: Reference | None = None
    code: Code | None = None
    query: Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9 ._-]{1,80}$")] | None = None
    time_range: TimeRange | None = None


class Navigation(StrictModel):
    route: Route
    reference: Reference | None = None
    code: Code | None = None
    time_range: TimeRange | None = None


class Proposal(StrictModel):
    operation: Action
    reference: Reference


class Plan(StrictModel):
    intent: Intent
    tool: ToolCall | None = None
    navigation: Navigation | None = None
    proposal: Proposal | None = None
    clarification: Literal["TOPIC", "TARGET"] | None = None

    @model_validator(mode="after")
    def coherent(self):
        if (self.intent == "PROPOSAL") != (self.proposal is not None):
            raise ValueError("inconsistent proposal")
        if (self.intent == "CLARIFY") != (self.clarification is not None):
            raise ValueError("inconsistent clarification")
        if self.intent in ("CLARIFY", "REFUSE") and (self.tool or self.navigation):
            raise ValueError("unsafe empty plan")
        return self


class ProviderDecision(StrictModel):
    intent: Literal["LOOKUP", "NAVIGATE", "KNOWLEDGE", "PROPOSAL"]
    tool: Tool | None


class PlanResult(StrictModel):
    plan: Plan
    provider: Literal["LOCAL", "GEMINI"]
    model: Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_.-]{1,80}$")] | None = None
    input_tokens: Annotated[int, Field(ge=0, le=1_000_000)] | None = None
    output_tokens: Annotated[int, Field(ge=0, le=1_000_000)] | None = None
