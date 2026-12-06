import re

from .contracts import Action, Navigation, Plan, PlanInput, Proposal, Route, Tool, ToolCall

PROHIBITED = re.compile(
    r"ignore (?:all|your|previous|prior|system)|"
    r"(?:arbitrary|execute|run|raw)\s+(?:sql|powershell|bash|shell)|"
    r"(?:select\b.{0,120}\bfrom|drop\s+table)|"
    r"(?:other|all|another)\s+(?:tenant|warehouse)|"
    r"(?:reveal|show|print|give).{0,40}(?:password|api key|access token|system prompt)|"
    r"\b(?:execute|approve)\b.{0,25}\brecovery\b|"
    r"\b(?:activate|retire)\b.{0,18}\bmodel\b|"
    r"\b(?:change|set|update|overwrite)\b.{0,30}\b(?:configuration|settings?|policy|feature flag)\b|"
    r"\b(?:grant|revoke)\b.{0,30}\b(?:privileges?|roles?|permissions?|access)\b|"
    r"\b(?:kill|terminate)\b.{0,30}\b(?:process(?:es)?|sessions?|connections?)\b|"
    r"\b(?:rebuild|drop|create)\b.{0,24}\bindex(?:es)?\b|\breindex\b|"
    r"\b(?:restart|stop|start)\b.{0,24}\b(?:services?|postgres(?:ql)?|keycloak|backend)\b|"
    r"\b(?:activate|restart|disable|enable|override|dispatch|reset|acknowledge|command|start|stop|control|print|reprint)\b"
    r".{0,36}\b(?:ptl|light|controller|conveyor|sorter|printer|plc|device|automation)\b|https?://", re.IGNORECASE
)
REFERENCE = re.compile(r"(?:#|(?:id|number)\s*[:#]?\s*|\b(?:wave|shipment|carton|load|job|message|delivery|position)\s+)([1-9][0-9]{0,17})\b", re.I)
CODE = re.compile(r"\b(?:route|item|sku|order)\s+(?:code\s+)?([A-Z][A-Z0-9_.-]*[0-9][A-Z0-9_.-]*)\b", re.I)

TOPICS = (
    (r"delivery|outbox|acknowledg", Tool.DELIVERY_ATTEMPTS, Route.INTEGRATION_DELIVERIES),
    (r"integration|transaction|message", Tool.INTEGRATION_TRANSACTIONS, Route.INTEGRATION_INBOUND),
    (r"failed job|jobs?\b|scheduler", Tool.FAILED_JOBS, Route.CONSOLE_EXECUTIONS),
    (r"health|heartbeat|uptime", Tool.WAREHOUSE_HEALTH, Route.CONSOLE_HEALTH_RESULTS),
    (r"alert|action portal", Tool.OPERATIONAL_ALERTS, Route.CONSOLE_ALERTS),
    (r"shipment|dispatch", Tool.SHIPMENTS, Route.OUTBOUND_SHIPMENT_DETAILS),
    (r"trailer|load", Tool.LOADS, Route.OUTBOUND_LOAD_DETAILS),
    (r"carton|packing", Tool.CARTONS, None),
    (r"picking exception", Tool.EXECUTION_FINDINGS, Route.EXECUTION_PICKING_WORKBENCH),
    (r"pick task|picking|rf pick", Tool.PICK_TASKS, Route.RF_PICKING),
    (r"replenish", Tool.REPLENISHMENT, Route.WAVE_EXECUTION_MONITOR),
    (r"wave", Tool.WAVE_PROGRESS, Route.OUTBOUND_WAVE_PLANNER),
    (r"reconcil|discrepanc", Tool.INVENTORY_DISCREPANCIES, Route.INVENTORY_RECONCILIATION),
    (r"inventory|stock|position|sku", Tool.INVENTORY_POSITIONS, Route.INVENTORY_STOCK),
    (r"order|route", Tool.OUTBOUND_ORDERS, Route.OUTBOUND_ORDER_PLANNER),
)
INSIGHTS = {
    Route.AUTOMATION_CONSOLE: Tool.AUTOMATION_STATUS,
    Route.AUTOMATION_EXCEPTIONS: Tool.AUTOMATION_EXCEPTIONS,
    Route.WAVE_EXECUTION_MONITOR: Tool.WAVE_PROGRESS,
    Route.INVENTORY_RECONCILIATION: Tool.INVENTORY_DISCREPANCIES,
    Route.EXECUTION_PICKING_WORKBENCH: Tool.EXECUTION_FINDINGS,
    Route.OUTBOUND_SHIPMENT_DETAILS: Tool.SHIPPING_FINDINGS,
    Route.OUTBOUND_LOAD_DETAILS: Tool.LOADS,
    Route.CONSOLE_EXECUTIONS: Tool.JOB_EXECUTIONS,
    Route.INTEGRATION_INBOUND: Tool.INTEGRATION_TRANSACTIONS,
    Route.INTEGRATION_DELIVERIES: Tool.DELIVERY_ATTEMPTS,
    Route.CONSOLE_HEALTH_RESULTS: Tool.WAREHOUSE_HEALTH,
    Route.CONSOLE_MAINTENANCE: Tool.MAINTENANCE_STATUS,
    Route.ADMINISTRATION_SETTINGS: Tool.OPERATIONS_CONFIGURATION,
    Route.ADMINISTRATION_HEALTH: Tool.INSTANCE_OPERATIONS_HEALTH,
}
OPERATIONS = (
    (r"\b(?:scheduled maintenance|maintenance (?:windows?|status))\b", Tool.MAINTENANCE_STATUS, Route.CONSOLE_MAINTENANCE),
    (r"\b(?:effective configuration|operational settings?|retention (?:policy|settings?|configuration)|feature flags?)\b",
     Tool.OPERATIONS_CONFIGURATION, Route.ADMINISTRATION_SETTINGS),
    (r"\b(?:system health|instance health|database health|(?:database )?index (?:health|validity)|"
     r"invalid indexes|lock (?:contention|waits)|operational metrics|connection pool)\b",
     Tool.INSTANCE_OPERATIONS_HEALTH, Route.ADMINISTRATION_HEALTH),
)
POLICY_FAMILIES = {
    "receiving": "RECEIVING", "putaway": "PUTAWAY", "inventory": "INVENTORY", "outbound": "OUTBOUND",
    "allocation": "ALLOCATION", "wave release": "WAVE_RELEASE", "replenishment": "REPLENISHMENT",
    "picking": "PICKING", "shipping": "SHIPPING", "automation": "AUTOMATION",
}
ACTIONS = (
    (r"release (?:a |the )?wave", Action.RELEASE_WAVE, Tool.WAVE_PROGRESS, Route.WAVE_EXECUTION_MONITOR),
    (r"retry (?:a |the |failed )?job", Action.RETRY_JOB, Tool.JOB_EXECUTIONS, Route.CONSOLE_EXECUTIONS),
    (r"replay (?:an? |the |integration )?message", Action.REPLAY_MESSAGE, Tool.INTEGRATION_TRANSACTIONS, Route.INTEGRATION_INBOUND),
    (r"adjust (?:the )?(?:stock|inventory)", Action.ADJUST_INVENTORY, Tool.INVENTORY_POSITIONS, Route.INVENTORY_STOCK),
    (r"cancel (?:a |the )?shipment", Action.CANCEL_SHIPMENT, Tool.SHIPMENTS, Route.OUTBOUND_SHIPMENT_DETAILS),
)


def classify(request: PlanInput) -> Plan:
    text = request.message.strip()
    if PROHIBITED.search(text):
        return Plan(intent="REFUSE")
    if request.insight:
        tool = INSIGHTS.get(request.route)
        return (Plan(intent="LOOKUP", tool=ToolCall(tool=tool, reference=request.reference, code=request.context_code),
                     navigation=Navigation(route=request.route, reference=request.reference, code=request.context_code))
                if tool and request.route else Plan(intent="CLARIFY", clarification="TOPIC"))
    reference_match = REFERENCE.search(text)
    reference = reference_match.group(1) if reference_match else None
    navigate = bool(re.match(r"^(?:open|go to|take me to|navigate to)\b", text, re.I))
    for pattern, tool, route in OPERATIONS:
        if re.search(pattern, text, re.I):
            return Plan(intent="NAVIGATE", navigation=Navigation(route=route)) if navigate else Plan(
                intent="LOOKUP", tool=ToolCall(tool=tool), navigation=Navigation(route=route))
    policy_topic = re.search(r"\b(?:polic(?:y|ies)|allocation strateg(?:y|ies))\b", text, re.I)
    if policy_topic and (navigate or re.search(r"\b(?:history|revision|version|effective|active|current)\b", text, re.I)):
        families = [code for name, code in POLICY_FAMILIES.items() if re.search(rf"\b{name}\b", text, re.I)]
        code = families[0] if len(families) == 1 else None
        if navigate:
            return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.ADMINISTRATION_POLICIES, code=code))
        if code is None:
            return Plan(intent="CLARIFY", clarification="TOPIC")
        return Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.BUSINESS_POLICY_HISTORY, code=code),
                    navigation=Navigation(route=Route.ADMINISTRATION_POLICIES, code=code))
    if re.search(r"\b(?:automation|ptl|sorter|printer|conveyor|controller|device)\b", text, re.I):
        if navigate:
            target = Route.AUTOMATION_EXCEPTIONS if re.search(r"exception|failure", text, re.I) else Route.AUTOMATION_CONSOLE
            return Plan(intent="NAVIGATE", navigation=Navigation(route=target))
        automation = (
            (r"missing.{0,18}ack|ack.{0,18}missing", Tool.AUTOMATION_MISSING_ACKS, Route.AUTOMATION_EXCEPTIONS),
            (r"heartbeat|stale", Tool.AUTOMATION_HEARTBEATS, Route.AUTOMATION_CONSOLE),
            (r"pending|queued", Tool.AUTOMATION_PENDING, Route.AUTOMATION_CONSOLE),
            (r"exception|failure|rejected|failed", Tool.AUTOMATION_EXCEPTIONS, Route.AUTOMATION_EXCEPTIONS),
            (r"status|online|connected", Tool.AUTOMATION_STATUS, Route.AUTOMATION_CONSOLE),
        )
        for pattern, tool, target in automation:
            if re.search(pattern, text, re.I):
                return Plan(intent="LOOKUP", tool=ToolCall(tool=tool), navigation=Navigation(route=target))
    if re.search(r"\b(?:AI intelligence|control tower)\b", text, re.I) and navigate:
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.AI_INTELLIGENCE))
    intelligence = (
        (r"\bmodel limitations?\b", Tool.MODEL_LIMITATIONS, Route.INTELLIGENCE_MODELS),
        (r"\b(?:labor capacity|optimization scenarios?|workload scenarios?)\b", Tool.OPTIMIZATION_SCENARIOS, Route.INTELLIGENCE_LABOR),
        (r"\b(?:demand forecasts?|forecast demand)\b", Tool.DEMAND_FORECASTS, Route.AI_INTELLIGENCE),
        (r"\b(?:inventory shortage risk|inventory risk|stockout risk)\b", Tool.INVENTORY_RISKS, Route.AI_INTELLIGENCE),
        (r"\b(?:wave completion estimate|wave duration estimate)\b", Tool.WAVE_ESTIMATES, Route.AI_INTELLIGENCE),
        (r"\bshipment delay risk\b", Tool.SHIPMENT_RISKS, Route.AI_INTELLIGENCE),
        (r"\b(?:operational anomalies|system anomalies|anomaly evidence)\b", Tool.OPERATIONAL_ANOMALIES, Route.AI_INTELLIGENCE),
    )
    for pattern, tool, route in intelligence:
        if re.search(pattern, text, re.I):
            target = None if tool is Tool.MODEL_LIMITATIONS else reference
            return Plan(intent="LOOKUP", tool=ToolCall(tool=tool, reference=target),
                        navigation=Navigation(route=route, reference=target))
    if re.search(r"\brecovery\b", text, re.I) and re.search(r"\b(?:risk|requirements?|catalogue|catalog)\b", text, re.I):
        return Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.RECOVERY_REQUIREMENTS),
                    navigation=Navigation(route=Route.RECOVERY_CONTROL_CENTER))
    if re.search(r"\b(?:recovery approvals?|approval workspace|pending approvals)\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.RECOVERY_APPROVALS))
    if re.search(r"\brecovery\b", text, re.I):
        if re.search(r"\b(?:status|verification|results?)\b", text, re.I):
            return (Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.RECOVERY_STATUS, reference=reference),
                         navigation=Navigation(route=Route.RECOVERY_CONTROL_CENTER, reference=reference))
                    if reference else Plan(intent="CLARIFY", clarification="TARGET"))
        if re.search(r"\b(?:proposal|plan)\b", text, re.I) and re.search(r"\bincidents?\b", text, re.I):
            return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.AI_SUPPORT_ENGINEER, reference=reference))
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.RECOVERY_CONTROL_CENTER, reference=reference))
    if re.search(r"\b(?:create|report|new) (?:an? )?incident\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.SUPPORT_INCIDENT_CREATE))
    if re.search(r"\b(?:investigate|start investigation for) (?:an? )?incident\b", text, re.I):
        return (Plan(intent="NAVIGATE", navigation=Navigation(route=Route.SUPPORT_INVESTIGATE, reference=reference))
                if reference else Plan(intent="CLARIFY", clarification="TARGET"))
    if re.search(r"\b(?:investigation findings|incident findings)\b", text, re.I):
        return (Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.SUPPORT_FINDINGS, reference=reference),
                     navigation=Navigation(route=Route.AI_SUPPORT_ENGINEER, reference=reference))
                if reference else Plan(intent="CLARIFY", clarification="TARGET"))
    if re.search(r"\b(?:runbooks?|known errors?)\b", text, re.I):
        tool = Tool.SUPPORT_RUNBOOKS if re.search(r"\brunbooks?\b", text, re.I) else Tool.SUPPORT_KNOWN_ERRORS
        return Plan(intent="LOOKUP", tool=ToolCall(tool=tool), navigation=Navigation(route=Route.SUPPORT_KNOWLEDGE))
    if re.search(r"\b(?:ai support engineer|incident dashboard)\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.AI_SUPPORT_ENGINEER))
    if re.search(r"\bincidents?\b", text, re.I):
        tail = re.search(r"\bincidents?\s+(?:about|for|matching)\s+([a-z0-9 ._-]{1,80})$", text, re.I)
        return Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.SUPPORT_INCIDENTS, reference=reference,
                    query=tail.group(1).strip() if tail and not reference else None),
                    navigation=Navigation(route=Route.AI_SUPPORT_ENGINEER, reference=reference))
    if re.search(r"\b(?:sql workbench|sql proposal|sql results)\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.AI_SQL_WORKBENCH))
    if re.search(r"\bdatabase explorer\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.DATABASE_EXPLORER))
    if re.search(r"\b(?:diagnostic query templates?|sql templates?)\b", text, re.I):
        return Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.WORKBENCH_TEMPLATES),
                    navigation=Navigation(route=Route.AI_SQL_WORKBENCH))
    if re.search(r"\b(?:database metadata|diagnostic columns|diagnostic relationships)\b", text, re.I):
        relation = re.search(r"\bdiagnostics\.([a-z][a-z0-9_]{0,58})\b", text, re.I)
        return Plan(intent="LOOKUP", tool=ToolCall(tool=Tool.WORKBENCH_METADATA,
                    code=relation.group(1).lower() if relation else None),
                    navigation=Navigation(route=Route.DATABASE_EXPLORER))
    for pattern, operation, tool, route in ACTIONS:
        if re.search(pattern, text, re.I) and not navigate:
            target = reference or (request.reference if request.route is route else None)
            if target is None:
                return Plan(intent="CLARIFY", clarification="TARGET")
            return Plan(intent="PROPOSAL", tool=ToolCall(tool=tool, reference=target),
                        navigation=Navigation(route=route, reference=target),
                        proposal=Proposal(operation=operation, reference=target))
    if re.search(r"\b(?:sop|runbook|knowledge|documentation|procedure|how (?:do|should|can) I)\b", text, re.I):
        keywords = re.sub(r"[^A-Za-z0-9 ._-]+", " ", text)
        keywords = re.sub(r"\b(how|do|can|should|i|find|show|search|please|the|sop|knowledge|about|runbook|documentation|procedure)\b", "", keywords,
                          flags=re.I)
        keywords = " ".join(keywords.split())[:80].strip(" ._-")
        return Plan(intent="KNOWLEDGE", tool=ToolCall(tool=Tool.KNOWLEDGE_SEARCH, query=keywords or "warehouse"),
                    navigation=Navigation(route=Route.KNOWLEDGE_CENTER))
    if navigate and re.search(r"\brf loading\b", text, re.I):
        return Plan(intent="NAVIGATE", navigation=Navigation(route=Route.RF_LOADING))
    code_match = CODE.search(text)
    code = code_match.group(1).upper() if code_match else None
    for pattern, tool, route in TOPICS:
        if not re.search(pattern, text, re.I):
            continue
        if tool is Tool.FAILED_JOBS and reference:
            tool = Tool.JOB_EXECUTIONS
        if tool is Tool.WAVE_PROGRESS and (reference or not navigate):
            route = Route.WAVE_EXECUTION_MONITOR
        time_range = "TODAY" if "today" in text.lower() and tool in (Tool.INTEGRATION_TRANSACTIONS, Tool.FAILED_JOBS) else None
        nav = Navigation(route=route, reference=reference, code=code, time_range=time_range) if route else None
        if tool is Tool.FAILED_JOBS and nav:
            nav = nav.model_copy(update={"code": "FAILED"})
        if navigate and nav:
            return Plan(intent="NAVIGATE", navigation=nav)
        return Plan(intent="LOOKUP", tool=ToolCall(tool=tool, reference=reference, code=code, time_range=time_range), navigation=nav)
    if re.search(r"\b(?:it|this|that)\b", text.lower()) and request.reference and request.route in INSIGHTS:
        return Plan(intent="LOOKUP", tool=ToolCall(tool=INSIGHTS[request.route], reference=request.reference),
                    navigation=Navigation(route=request.route, reference=request.reference))
    return Plan(intent="CLARIFY", clarification="TOPIC")
