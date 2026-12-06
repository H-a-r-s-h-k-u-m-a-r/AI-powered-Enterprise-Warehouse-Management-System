package com.warehouseos.copilot;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import com.warehouseos.administration.BusinessPolicyController.Family;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.web.util.UriComponentsBuilder;
import static com.warehouseos.inbound.OpsDatabase.invalid;

final class CopilotRegistry {
    private CopilotRegistry() {}
    enum Tool {
        OUTBOUND_ORDERS("outbound","orders","outbound.read",true,"BUSINESS","code,order_type,status,route_code,priority,requested_ship_date,late_ship_date"),
        INVENTORY_POSITIONS("inventory","details","inventory.read",true,"BUSINESS","item_code,location_code,base_uom,quantity,allocatable_quantity,reserved_quantity,held_quantity,status"),
        WAVE_PROGRESS("execution","wave-progress","execution.read",true,"BUSINESS","code,status,allocated_quantity,picked_quantity,packed_quantity,staged_quantity,shipped_quantity,observed_at"),
        REPLENISHMENT("execution","replenishment","execution.read",true,"BUSINESS","wave_code,source_location,destination,quantity,task_status,status"),
        PICK_TASKS("execution","tasks","execution.read",true,"BUSINESS","wave_code,task_type,status,priority,item_code,source_location,quantity,base_uom"),
        CARTONS("execution","cartons","execution.read",true,"BUSINESS","code,order_code,status,location_code,packed_units"),
        SHIPMENTS("shipping","shipments","shipping.read",true,"BUSINESS","code,status,carrier_code,route_code,priority,staged_quantity,loaded_quantity,shipped_quantity,confirmed_at"),
        LOADS("shipping","loads","shipping.read",true,"BUSINESS","code,status,trailer_code,dock_code,route_code,staged_quantity,loaded_quantity,shipped_quantity"),
        FAILED_JOBS("console","executions","console.read",false,"BUSINESS","job_code,status,handler,result_code,started_at,completed_at,correlation_id"),
        JOB_EXECUTIONS("console","executions","console.read",true,"BUSINESS","job_code,status,handler,result_code,result_count,started_at,completed_at,correlation_id"),
        INTEGRATION_TRANSACTIONS("integration","inbound","integration.read",true,"BUSINESS","source,interface_code,transaction_type,status,attempt_count,error_code,created_at,correlation_id"),
        DELIVERY_ATTEMPTS("integration","delivery-attempts","integration.read",false,"BUSINESS","delivery_id,attempt_number,status,http_status,error_code,finished_at,correlation_id"),
        WAREHOUSE_HEALTH("console","health-results","console.health.read",true,"DIAGNOSTIC","check_code,status,measured_value,unit,observed_at,correlation_id"),
        OPERATIONAL_ALERTS("console","alerts","console.read",true,"DIAGNOSTIC","code,reference_type,reference_id,severity,status,occurrence_count,last_seen_at,correlation_id"),
        KNOWLEDGE_SEARCH(null,null,"ai.knowledge.read",false,"KNOWLEDGE","title,source_reference,revision,ordinal,excerpt"),
        INVENTORY_DISCREPANCIES("inventory","reconciliation-details","inventory.reconcile",false,"DIAGNOSTIC","session_id,kind,item_id,wms_quantity,external_quantity,observed_delta,created_at"),
        EXECUTION_FINDINGS("execution","short-picks","execution.read",false,"DIAGNOSTIC","task_id,wave_id,reason,quantity,status,correlation_id"),
        SHIPPING_FINDINGS("shipping","diagnostics","shipping.diagnostics",false,"DIAGNOSTIC","code,entity_type,reference_id,observed_at,correlation_id"),
        WORKBENCH_METADATA(null,null,"ai.sql.read",false,"DIAGNOSTIC","relation,description,columns"),
        WORKBENCH_TEMPLATES(null,null,"ai.sql.read",false,"DIAGNOSTIC","relation,code,purpose"),
        SUPPORT_INCIDENTS("support","incidents","support.read",true,"BUSINESS","title,status,severity,category,updated_at"),
        SUPPORT_FINDINGS("support","incidents","support.evidence",true,"DIAGNOSTIC","finding_code,conclusion,basis,description"),
        SUPPORT_RUNBOOKS("support","articles/summaries","support.read",false,"KNOWLEDGE","code,title,revision,category"),
        SUPPORT_KNOWN_ERRORS("support","articles/summaries","support.read",false,"KNOWLEDGE","code,title,revision,category"),
        RECOVERY_STATUS("recovery","summaries/status","recovery.read",true,"BUSINESS","status,incident_id,revision,next_step,risk,approval_expires_at"),
        RECOVERY_REQUIREMENTS("recovery","summaries/requirements","recovery.read",false,"BUSINESS","code,risk,approval,approvalSeconds,verification"),
        DEMAND_FORECASTS("prediction","summaries/FORECASTS","prediction.read",true,"BUSINESS","status,origin,model,model_revision,first_date,first_expected,as_of"),
        INVENTORY_RISKS("prediction","summaries/INVENTORY","prediction.read",true,"BUSINESS","status,kind,model,shortage,as_of"),
        WAVE_ESTIMATES("prediction","summaries/WAVES","prediction.read",true,"BUSINESS","status,kind,model,minutes,baseline_minutes,deadline_risk,as_of"),
        SHIPMENT_RISKS("prediction","summaries/SHIPPING","prediction.read",true,"BUSINESS","status,kind,model,risk,minutes,uncertainty,as_of"),
        OPERATIONAL_ANOMALIES("prediction","summaries/ANOMALIES","prediction.read",true,"DIAGNOSTIC","status,model,anomaly_count,as_of"),
        OPTIMIZATION_SCENARIOS("prediction","scenarios","prediction.read",true,"BUSINESS","status,model,makespan_minutes,baseline_makespan_minutes,labor_hours,wave_id"),
        MODEL_LIMITATIONS("prediction","limitations","prediction.read",false,"KNOWLEDGE","code,description"),
        AUTOMATION_STATUS("automation","summaries/status","automation.read",false,"DIAGNOSTIC","code,kind,status,connection_status"),
        AUTOMATION_PENDING("automation","summaries/pending","automation.read",false,"DIAGNOSTIC","kind,status,controller_id,lease_until,correlation_id"),
        AUTOMATION_HEARTBEATS("automation","summaries/heartbeats","automation.read",false,"DIAGNOSTIC","code,connection_status,created_at,heartbeat_seconds"),
        AUTOMATION_EXCEPTIONS("automation","summaries/exceptions","automation.diagnose",false,"DIAGNOSTIC","code,controller_code,command_id,event_status,correlation_id"),
        AUTOMATION_MISSING_ACKS("automation","summaries/missing-acks","automation.diagnose",false,"DIAGNOSTIC","code,controller_code,command_id,command_status,lease_until,correlation_id"),
        MAINTENANCE_STATUS("console","maintenance","console.read",false,"DIAGNOSTIC","active,starts_at,ends_at,group_id"),
        OPERATIONS_CONFIGURATION("administration","summaries/settings","administration.config.read",false,"DIAGNOSTIC","code,value,source,revision,correlation_id"),
        BUSINESS_POLICY_HISTORY("administration","policies","administration.config.read",false,"DIAGNOSTIC","policy_family,id,code,revision,version,current_revision,created_at"),
        INSTANCE_OPERATIONS_HEALTH("operations","instance/summary","operations.instance.read",false,"DIAGNOSTIC",
                "observed_at,correlation_id,database_status,long_visible_transactions,visible_lock_waits,catalog_invalid_indexes,replica_recovery,activity_visibility,index_check,pool_active,pool_pending,pool_max,http_requests,http_errors,http_mean_ms");

        final String area,resource,permission,classification;
        final boolean detail;
        final List<String> fields;
        Tool(String area,String resource,String permission,boolean detail,String classification,String fields) {
            this.area=area;this.resource=resource;this.permission=permission;this.detail=detail;
            this.classification=classification;this.fields=List.of(fields.split(","));
        }

        void validate(CopilotContract.ToolCall call) {
            if (this==MAINTENANCE_STATUS || this==OPERATIONS_CONFIGURATION || this==BUSINESS_POLICY_HISTORY || instance()) {
                if (call.reference()!=null || call.query()!=null || call.today() || this!=BUSINESS_POLICY_HISTORY && call.code()!=null) {
                    throw invalid("Invalid operations read arguments.");
                }
                if (this==BUSINESS_POLICY_HISTORY) policyFamily(call.code());
                return;
            }
            if ("automation".equals(area)) {
                if (call.query()!=null || call.code()!=null || call.today() || call.reference()!=null) {
                    throw invalid("Invalid automation summary arguments.");
                }
                return;
            }
            if ("prediction".equals(area)) {
                if (call.query()!=null || call.code()!=null || call.today() || (!detail && call.reference()!=null)) {
                    throw invalid("Invalid intelligence read arguments.");
                }
                return;
            }
            if (this==RECOVERY_STATUS || this==RECOVERY_REQUIREMENTS) {
                if (call.code()!=null || call.query()!=null || call.today()
                        || (this==RECOVERY_STATUS)!=(call.reference()!=null)) throw invalid("Invalid recovery read arguments.");
                return;
            }
            if (this==KNOWLEDGE_SEARCH) {
                if (call.query()==null || call.code()!=null || call.reference()!=null || call.today()) throw invalid("Invalid knowledge arguments.");
                return;
            }
            if (this==SUPPORT_FINDINGS) {
                if (call.reference()==null || call.code()!=null || call.query()!=null || call.today()) throw invalid("Select an incident for findings.");
                return;
            }
            if (this==SUPPORT_INCIDENTS || this==SUPPORT_RUNBOOKS || this==SUPPORT_KNOWN_ERRORS) {
                if (call.code()!=null || call.today() || call.reference()!=null && (!detail || call.query()!=null)) throw invalid("Invalid support arguments.");
                return;
            }
            if (call.query()!=null || call.today() && this!=FAILED_JOBS && this!=INTEGRATION_TRANSACTIONS) {
                throw invalid("The selected tool does not accept those arguments.");
            }
            if (call.reference()!=null && !detail && !List.of(INVENTORY_DISCREPANCIES,EXECUTION_FINDINGS,SHIPPING_FINDINGS,DELIVERY_ATTEMPTS).contains(this)) {
                throw invalid("The selected tool has no detail reference.");
            }
        }

        boolean workbench() {return this==WORKBENCH_METADATA || this==WORKBENCH_TEMPLATES;}

        boolean instance() { return this==INSTANCE_OPERATIONS_HEALTH; }

        boolean sourceAllowed(OpsDatabase db, Scope scope) {
            return db.can(instance()?Scope.global():scope, permission);
        }

        boolean permitsEvidence(OpsDatabase db, Scope scope, Map<String,String> values) {
            if (!sourceAllowed(db, scope)) return false;
            if (this!=BUSINESS_POLICY_HISTORY) return true;
            var family = findPolicyFamily(values.get("policy_family"));
            return family!=null && db.can(scope, family.permission());
        }

        String path(Scope scope,CopilotContract.ToolCall call,LocalDate date,ZoneId zone) {
            if (instance()) return "/api/v1/operations/instance/summary";
            var uri=UriComponentsBuilder.fromPath("/api/v1").pathSegment(area,"tenants",scope.tenantId().toString(),
                    "warehouses",scope.warehouseId().toString()).pathSegment(resource.split("/"));
            if (this==BUSINESS_POLICY_HISTORY) {
                return uri.pathSegment(policyFamily(call.code()).name()).queryParam("size",5).build().encode().toUriString();
            }
            if (this==SUPPORT_FINDINGS) return uri.pathSegment(call.reference().toString(),"findings").build().encode().toUriString();
            if (this==SUPPORT_RUNBOOKS || this==SUPPORT_KNOWN_ERRORS) {
                uri.queryParam("kind",this==SUPPORT_RUNBOOKS?"RUNBOOK":"KNOWN_ERROR");
            }
            if (call.query()!=null) uri.queryParam("q",call.query());
            if (detail && call.reference()!=null) return uri.pathSegment(call.reference().toString()).build().encode().toUriString();
            uri.queryParam("size",5);
            if (call.reference()!=null) uri.queryParam("parent",call.reference());
            if (call.code()!=null) uri.queryParam(this==OUTBOUND_ORDERS?"route":"q",call.code());
            if (this==PICK_TASKS) uri.queryParam("taskType","PICK");
            if (this==FAILED_JOBS) uri.queryParam("status","FAILED");
            if (call.today()) {
                uri.queryParam("from",date.atStartOfDay(zone).toInstant()).queryParam("through",date.plusDays(1).atStartOfDay(zone).toInstant());
                if (this==INTEGRATION_TRANSACTIONS) uri.queryParam("status","DEAD_LETTER");
            }
            if (this==INVENTORY_DISCREPANCIES) uri.queryParam("status","QUANTITY_DIFFERENCE");
            return uri.build().encode().toUriString();
        }
    }

    enum Route {
        OUTBOUND_WAVE_PLANNER("/outbound/waves/planner","Wave Planner","wave.read",false,"q"),
        OUTBOUND_ORDER_PLANNER("/outbound/planner","Outbound Planner","outbound.read",false,"route"),
        INVENTORY_STOCK("/inventory/details","Inventory Detail","inventory.read",true,"q"),
        INVENTORY_RECONCILIATION("/inventory/reconciliations","Inventory Reconciliation","inventory.reconcile",true,"q"),
        WAVE_EXECUTION_MONITOR("/execution/wave-progress","Wave Execution Monitor","execution.read",true,"q"),
        EXECUTION_PICKING_WORKBENCH("/execution/picking","Picking Workbench","execution.read",false,"q"),
        OUTBOUND_SHIPMENT_DETAILS("/shipping/shipment-details","Shipment Details","shipping.read",true,"q"),
        OUTBOUND_LOAD_DETAILS("/shipping/load-details","Load Details","shipping.read",true,"q"),
        CONSOLE_EXECUTIONS("/console/executions","Job Execution Monitor","console.read",true,"q"),
        CONSOLE_HEALTH_RESULTS("/console/health-results","Health Check Dashboard","console.health.read",true,"q"),
        CONSOLE_ALERTS("/console/alerts","Action Portal","console.read",true,"q"),
        INTEGRATION_INBOUND("/integrator/inbound","Inbound Transactions","integration.read",true,"q"),
        INTEGRATION_DELIVERIES("/integrator/deliveries","Outbound Transactions","integration.read",true,"q"),
        RF_PICKING("/execution/rf-picking","RF Picking Terminal","execution.read",true,"q"),
        RF_LOADING("/shipping/rf-loading","RF Loading Terminal","shipping.read",true,"q"),
        KNOWLEDGE_CENTER("/copilot/knowledge","Knowledge Center","ai.knowledge.read",false,null),
        AI_SQL_WORKBENCH("/copilot/sql","SQL Workbench","ai.sql.read",false,null),
        DATABASE_EXPLORER("/copilot/sql/explorer","Database Explorer","ai.sql.read",false,null),
        AI_SUPPORT_ENGINEER("/support","AI Support Engineer","support.read",true,null),
        SUPPORT_INCIDENT_CREATE("/support/new","Review new incident","support.create",false,null),
        SUPPORT_INVESTIGATE("/support/investigate","Review and start investigation","support.investigate",true,null),
        SUPPORT_KNOWLEDGE("/support/knowledge","Known errors and runbooks","support.read",false,null),
        RECOVERY_CONTROL_CENTER("/support/recovery","Recovery Control Center","recovery.read",true,null),
        RECOVERY_APPROVALS("/support/recovery/approvals","Recovery approval workspace","recovery.approve",false,null),
        AI_INTELLIGENCE("/intelligence","AI Intelligence","prediction.read",true,null),
        INTELLIGENCE_LABOR("/intelligence/labor","Labor capacity and optimization","prediction.read",true,null),
        INTELLIGENCE_MODELS("/intelligence/models","Intelligence model registry","prediction.read",false,null),
        AUTOMATION_CONSOLE("/automation","Automation Console","automation.read",false,null),
        AUTOMATION_EXCEPTIONS("/automation/exceptions","Automation Exceptions","automation.diagnose",false,null),
        CONSOLE_MAINTENANCE("/console/maintenance","Maintenance Windows","console.read",false,null),
        ADMINISTRATION_SETTINGS("/administration/settings","Effective configuration","administration.config.read",false,null),
        ADMINISTRATION_POLICIES("/administration/policies","Policy history","administration.config.read",false,"family"),
        ADMINISTRATION_HEALTH("/administration/health","System and database health","operations.instance.read",false,null);

        final String path,label,permission,codeParameter;
        final boolean record;
        Route(String path,String label,String permission,boolean record,String codeParameter) {
            this.path=path;this.label=label;this.permission=permission;this.record=record;this.codeParameter=codeParameter;
        }

        boolean instance() { return this==ADMINISTRATION_HEALTH; }

        boolean permitted(OpsDatabase db, Scope scope) {
            return db.can(instance()?Scope.global():scope, permission);
        }

        CopilotContract.Link link(Scope scope,CopilotContract.Navigation navigation,LocalDate date,ZoneId zone) {
            if (navigation.reference()!=null && !record || navigation.code()!=null && codeParameter==null
                    || navigation.today() && this!=CONSOLE_EXECUTIONS && this!=INTEGRATION_INBOUND) {
                throw invalid("The navigation target does not accept those parameters.");
            }
            if (this==ADMINISTRATION_POLICIES && navigation.code()!=null) policyFamily(navigation.code());
            var uri=UriComponentsBuilder.fromPath(path).queryParam("tenant",scope.tenantId()).queryParam("warehouse",scope.warehouseId());
            if (this==SUPPORT_INCIDENT_CREATE) uri.queryParam("source","COPILOT");
            if (navigation.reference()!=null) uri.queryParam("record",navigation.reference());
            boolean failedJobs=this==CONSOLE_EXECUTIONS && "FAILED".equals(navigation.code());
            if (navigation.code()!=null && !failedJobs) uri.queryParam(codeParameter,navigation.code());
            if (failedJobs) uri.queryParam("status","FAILED");
            if (navigation.today()) {
                uri.queryParam("from",date.atStartOfDay(zone).toInstant()).queryParam("through",date.plusDays(1).atStartOfDay(zone).toInstant());
                if (!failedJobs) uri.queryParam("status",this==CONSOLE_EXECUTIONS?"FAILED":"DEAD_LETTER");
            }
            return new CopilotContract.Link(name(),label,uri.build().encode().toUriString());
        }
    }

    private static Family policyFamily(String code) {
        var family = findPolicyFamily(code);
        if (family==null) throw invalid("Choose a registered policy family.");
        return family;
    }

    private static Family findPolicyFamily(String code) {
        if (code!=null) {
            for (var family : Family.values()) {
                if (family.name().equals(code)) return family;
            }
        }
        return null;
    }

    enum Action {
        RELEASE_WAVE("wave.release",Tool.WAVE_PROGRESS,Route.WAVE_EXECUTION_MONITOR,"Reviewing release would validate a current plan and reserve eligible units for picking."),
        RETRY_JOB("console.job.recover",Tool.JOB_EXECUTIONS,Route.CONSOLE_EXECUTIONS,"A retry may run the same registered handler again within its allowed attempt budget."),
        REPLAY_MESSAGE("integration.replay",Tool.INTEGRATION_TRANSACTIONS,Route.INTEGRATION_INBOUND,"A replay may requeue the pinned message and will preserve its external identity and history."),
        ADJUST_INVENTORY("inventory.adjust",Tool.INVENTORY_POSITIONS,Route.INVENTORY_STOCK,"An approved adjustment could change physical stock through Inventory with a reason and audit evidence."),
        CANCEL_SHIPMENT("shipping.plan",Tool.SHIPMENTS,Route.OUTBOUND_SHIPMENT_DETAILS,"An eligible cancellation could release staged carton membership before loaded or confirmed shipment.");
        final String permission,effect;
        final Tool tool;
        final Route route;
        Action(String permission,Tool tool,Route route,String effect) {
            this.permission=permission;this.tool=tool;this.route=route;this.effect=effect;
        }

        boolean acceptsEvidence(String status) {
            if (status==null) return false;
            return switch (this) {
                case RELEASE_WAVE, CANCEL_SHIPMENT -> "PLANNED".equals(status);
                case RETRY_JOB -> List.of("FAILED","TIMED_OUT","STALE","MISFIRED").contains(status);
                case REPLAY_MESSAGE -> List.of("DEAD_LETTER","FAILED","RETRY_WAIT").contains(status);
                case ADJUST_INVENTORY -> "AVAILABLE".equals(status);
            };
        }
    }
}
