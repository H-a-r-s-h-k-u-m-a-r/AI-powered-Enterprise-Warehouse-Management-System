package com.warehouseos.recovery;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.warehouseos.copilot.CopilotRedaction;
import com.warehouseos.foundation.CatalogNotFound;
import com.warehouseos.foundation.CatalogPagination;
import com.warehouseos.foundation.ResultPage;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import static com.warehouseos.inbound.OpsDatabase.*;
import static com.warehouseos.recovery.RecoveryAction.numeric;

@Service
@Profile("local")
class RecoveryStore {
    static final String READ="recovery.read", CREATE="recovery.create", APPROVE="recovery.approve", REJECT="recovery.reject",
            EXECUTE="recovery.execute", VERIFY="recovery.verify", CANCEL="recovery.cancel", AUDIT="recovery.audit", POLICY="recovery.policy";
    static final String SCOPED=" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id ";
    static final String PLAN=" AND request_id=:id AND revision=:revision ";
    static final String REQUEST="recovery.request";
    private static final TypeReference<Map<String,Object>> JSON_MAP=new TypeReference<>() {};

    interface ExactInput {
        @JsonAnySetter
        default void rejectUnknownField(String field,Object ignored) {
            throw invalid("The recovery command contains an unsupported field.");
        }
    }

    record Choice(@NotNull RecoveryAction action,@Positive long evidenceId) implements ExactInput {}
    record Draft(@NotBlank @Size(max=280) String reason,@NotNull @Size(min=1,max=3) List<@NotNull @Valid Choice> steps,
                 @Positive Long suggestionId) implements ExactInput {}
    record Create(@Positive long incidentId,@Positive long investigationId,@NotNull @Valid Draft draft) implements ExactInput {}
    enum Decision { SUBMIT, APPROVE, REJECT, REQUEST_REVISION, CANCEL, REVOKE, EXPIRE }
    record Review(@NotNull Decision decision,@NotBlank @Size(max=280) String reason) implements ExactInput {}
    record Policy(@Min(1) @Max(5) int risk,@Min(30) @Max(1800) int approvalSeconds,@NotBlank @Size(max=280) String reason) implements ExactInput {}
    record CurrentPolicy(long revision,int risk,int seconds) {}
    record Step(RecoveryAction action,long evidence,long target,long version,CurrentPolicy policy,Map<String,Object> before) {}

    private final OpsDatabase db;
    private final ObjectMapper mapper;

    RecoveryStore(OpsDatabase db,ObjectMapper mapper) { this.db=db;this.mapper=mapper; }

    Scope scope(long tenant,long warehouse,String permission) {
        var scope=db.scope(tenant,warehouse,READ);
        db.scope(tenant,warehouse,"support.read");
        if (!READ.equals(permission)) db.scope(tenant,warehouse,permission);
        return scope;
    }

    ResultPage<Map<String,Object>> list(Scope scope,CatalogPagination page,String status,Long incident) {
        var paging=page.toPageRequest();
        String query=" FROM recovery.request"+SCOPED+" AND (:status='' OR status=:status) AND (:incident=0 OR incident_id=:incident) ";
        var args=v("status",status,"incident",incident==null?0:incident,"limit",paging.getPageSize(),"offset",paging.getOffset());
        var items=db.rows("SELECT id,incident_id,investigation_id,requester_id,revision,version,status,next_step,created_at"+query
                +"ORDER BY id DESC LIMIT :limit OFFSET :offset",scope,args).stream().map(OpsDatabase::present).toList();
        return ResultPage.of(items,paging,db.count("SELECT count(*)"+query,scope,args));
    }

    List<Map<String,Object>> catalogue(Scope scope) {
        return db.rows("SELECT * FROM recovery.action_registry ORDER BY code",scope,Map.of()).stream().map(row -> {
            var action=RecoveryAction.valueOf((String)row.get("code"));
            var policy=policy(scope,action);
            return v("code",action.name(),"domain",row.get("domain"),"targetKind",action.source,"risk",RecoveryAction.riskName(policy.risk()),
                    "policyRevision",policy.revision(),"approvalSeconds",policy.seconds(),"readPermission",action.read,
                    "writePermission",action.write,"targetParameter","positive integer derived from evidence","available",policy.risk()<4,
                    "economicEffect",action.expected,"verification",action.verification,"preconditions",action.eligible.stream().sorted().toList(),
                    "approval",policy.risk()==1?"Explicit confirmation":policy.risk()==2?"Authorized approval":policy.risk()==3?"Independent approval":"Specialist review",
                    "timeoutSeconds",RecoveryAction.TIMEOUT_SECONDS,"retry","Review and fresh approval after reconciliation",
                    "compensation","Escalate for a separately authorized domain procedure");
        }).toList();
    }

    @Transactional
    public CurrentPolicy publishPolicy(Scope scope,RecoveryAction action,String expected,Policy command) {
        var current=policy(scope,action);
        match(expected,current.revision());
        if (command.risk()<action.minimumRisk) throw invalid("The policy cannot lower the registered action's risk floor.");
        db.execute("""
                INSERT INTO workbench.warehouse_scope(tenant_id,warehouse_id,company_id)
                VALUES (:tenant_id,:warehouse_id,:company) ON CONFLICT (tenant_id,warehouse_id) DO NOTHING
                """,scope,v("company",scope.companyId()));
        db.lock(scope);
        match(expected,policy(scope,action).revision());
        db.insert("recovery.policy",scope,v("action",action.name(),"revision",current.revision()+1,"risk",command.risk(),
                "approval_seconds",command.approvalSeconds(),"actor_id",db.actor(),"reason",reason(command.reason()),"correlation_id",db.correlation()));
        return policy(scope,action);
    }

    CurrentPolicy policy(Scope scope,RecoveryAction action) {
        var latest=db.optional("SELECT revision,risk,approval_seconds FROM recovery.policy"+SCOPED+" AND action=:action ORDER BY revision DESC LIMIT 1",
                scope,v("action",action.name()));
        return latest==null?new CurrentPolicy(0,action.minimumRisk,RecoveryAction.DEFAULT_APPROVAL_SECONDS):
                new CurrentPolicy(numeric(latest,"revision"),Math.max(action.minimumRisk,(int)numeric(latest,"risk")),(int)numeric(latest,"approval_seconds"));
    }

    List<Map<String,Object>> candidates(Scope scope,long incident,long investigation) {
        investigation(scope,incident,investigation);
        var found=new ArrayList<Map<String,Object>>();
        for (var ref:db.rows("""
                SELECT id,source,source_reference,source_permission FROM support.evidence
                  WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND investigation_id=:run
                    AND observation='OBSERVED' AND observed_at>statement_timestamp()-interval '1 hour'
                  ORDER BY id LIMIT 66
                """,scope,v("run",investigation))) {
            for (var action:RecoveryAction.values()) {
                if (!action.source.equals(ref.get("source")) || !db.can(scope,action.read) || !db.can(scope,action.write)
                        || !visibleSource(scope,ref)) continue;
                try {
                    var step=prepare(scope,investigation,new Choice(action,number(ref,"id")));
                    if (found.size()<12) found.add(v("action",action.name(),"evidenceId",Long.toString(step.evidence()),
                            "targetId",Long.toString(step.target()),"targetVersion",Long.toString(step.version()),
                            "risk",RecoveryAction.riskName(step.policy().risk()),"before",step.before()));
                } catch (ResponseStatusException | CatalogNotFound | AccessDeniedException ignored) {
                    // Historical evidence may point at a record that is no longer eligible.
                }
            }
        }
        return List.copyOf(found);
    }

    @Transactional
    public Map<String,Object> create(Scope scope,Create incoming) {
        requireActor(scope,db.actor(),List.of(READ,CREATE,"support.read","support.evidence"));
        investigation(scope,incoming.incidentId(),incoming.investigationId());
        var steps=preparePlan(scope,incoming.investigationId(),incoming.draft());
        var record=db.insert(REQUEST,scope,v("incident_id",incoming.incidentId(),"investigation_id",incoming.investigationId(),
                "requester_id",db.actor(),"revision",1,"status","DRAFT","correlation_id",db.correlation()));
        savePlan(scope,record,incoming.draft(),steps);
        history(scope,record,"DRAFT_CREATED",Map.of());
        db.audit("CREATE","recovery_request",scope,null,v("id",record.get("id"),"status","DRAFT","revision",1));
        return summary(record);
    }

    @Transactional
    public Map<String,Object> revise(Scope scope,long id,String expected,Draft draft) {
        requireActor(scope,db.actor(),List.of(READ,CREATE,"support.read","support.evidence"));
        var current=request(scope,id,true);
        match(expected,number(current,"version"));
        if (number(current,"requester_id")!=db.actor()) throw new AccessDeniedException("Only the requester can revise the plan.");
        if (!List.of("DRAFT","REVISION_REQUIRED","SUBMITTED","APPROVED","REJECTED","REVOKED","EXPIRED","FAILED").contains(current.get("status"))
                || number(current,"next_step")!=1 || receipt(scope,current,1)!=null) throw conflict("Create a new recovery request for incomplete work.");
        investigation(scope,number(current,"incident_id"),number(current,"investigation_id"));
        var steps=preparePlan(scope,number(current,"investigation_id"),draft);
        var next=db.revise(REQUEST,scope,current,v("revision",number(current,"revision")+1,"status","DRAFT"));
        savePlan(scope,next,draft,steps);
        history(scope,next,"DRAFT_REVISED",v("priorRevision",current.get("revision")));
        db.audit("REVISE","recovery_request",scope,v("id",id,"revision",current.get("revision")),v("id",id,"revision",next.get("revision")));
        return summary(next);
    }

    private List<Step> preparePlan(Scope scope,long investigation,Draft draft) {
        var steps=draft.steps().stream().map(choice -> prepare(scope,investigation,choice)).toList();
        if (steps.stream().map(step -> step.action()+":"+step.target()).distinct().count()!=steps.size()) {
            throw invalid("Each recovery step must address a distinct target.");
        }
        if (draft.suggestionId()!=null) {
            var suggestion=db.one("SELECT actor_id,action,evidence_id FROM recovery.suggestion"+SCOPED+" AND investigation_id=:run AND id=:id",
                    scope,v("run",investigation,"id",draft.suggestionId()),"Recovery suggestion");
            if (number(suggestion,"actor_id")!=db.actor() || steps.stream().noneMatch(step -> step.action().name().equals(suggestion.get("action"))
                    && step.evidence()==number(suggestion,"evidence_id"))) throw invalid("Choose a suggestion from this session and evidence set.");
        }
        return steps;
    }

    Step prepare(Scope scope,long investigation,Choice choice) {
        var action=choice.action();
        requireCurrent(scope,action==RecoveryAction.REPLAY_SHIPMENT_DELIVERY
                ?List.of(action.read,action.write,"shipping.read"):List.of(action.read,action.write));
        var policy=policy(scope,action);
        if (policy.risk()>=4) throw new ResponseStatusException(HttpStatus.CONFLICT,"This policy sends the operation to specialist review.");
        long target=evidenceTarget(scope,investigation,choice.evidenceId(),action);
        var before=action.snapshot(db,scope,target,false);
        action.requireEligible(before);
        requireCurrent(scope,action.businessPermissions(before));
        return new Step(action,choice.evidenceId(),target,numeric(before,"version"),policy,before);
    }

    long evidenceTarget(Scope scope,long run,long id,RecoveryAction action) {
        var row=db.one("""
                SELECT source,source_reference,source_permission,facts::text AS facts FROM support.evidence
                WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND investigation_id=:run AND id=:id
                  AND observation='OBSERVED' AND observed_at>statement_timestamp()-interval '1 hour' AND facts<>'{}'::jsonb
                """,scope,v("run",run,"id",id),"Current recovery evidence");
        if (!visibleSource(scope,row) || !action.source.equals(row.get("source"))
                || !(row.get("source_reference") instanceof String value) || !value.matches("[1-9][0-9]{0,17}")
                || !value.equals(mapper.readTree((String)row.get("facts")).path("id").asString())) {
            throw invalid("The evidence does not establish a permitted typed target for this action.");
        }
        return Long.parseLong(value);
    }

    private boolean visibleSource(Scope scope,Map<String,Object> evidence) {
        return db.can(scope,"support.evidence") && evidence.get("source_permission") instanceof String permission && db.can(scope,permission);
    }

    void investigation(Scope scope,long incident,long investigation) {
        db.scope(scope.tenantId(),scope.warehouseId(),"support.evidence");
        db.one("""
                SELECT i.id FROM support.investigation r JOIN support.incident i
                ON (i.tenant_id,i.warehouse_id,i.id)=(r.tenant_id,r.warehouse_id,r.incident_id)
                WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id AND i.id=:incident AND r.id=:run
                  AND r.purpose='INVESTIGATE' AND r.status IN ('COMPLETE','PARTIAL') AND i.status IN ('INVESTIGATING','ESCALATED','WAITING_VERIFICATION')
                """,scope,v("incident",incident,"run",investigation),"Active incident and completed investigation");
    }

    private void savePlan(Scope scope,Map<String,Object> record,Draft draft,List<Step> steps) {
        long id=number(record,"id"), run=number(record,"investigation_id"), revision=number(record,"revision");
        String rationale=reason(draft.reason());
        var canonical=steps.stream().map(step -> v("action",step.action().name(),"target",step.target(),"version",step.version(),
                "evidence",step.evidence(),"before",step.before(),"policy",step.policy())).toList();
        var digest=db.fingerprint(v("tenant",scope.tenantId(),"warehouse",scope.warehouseId(),"request",id,"revision",revision,
                "investigation",run,"reason",rationale,"steps",canonical));
        db.insert("recovery.plan",scope,v("request_id",id,"revision",revision,"investigation_id",run,"digest",digest,
                "rationale",rationale,"risk",steps.stream().mapToInt(step->step.policy().risk()).max().orElseThrow(),
                "approval_seconds",steps.stream().mapToInt(step->step.policy().seconds()).min().orElseThrow(),"suggestion_id",draft.suggestionId(),
                "actor_id",db.actor(),"correlation_id",db.correlation()));
        int sequence=0;
        for (var step:steps) {
            db.execute("""
                    INSERT INTO recovery.plan_step(tenant_id,warehouse_id,request_id,investigation_id,revision,sequence,action,evidence_id,
                        target_id,target_version,policy_revision,before_state,idempotency_key)
                    VALUES (:tenant_id,:warehouse_id,:id,:run,:revision,:sequence,:action,:evidence,:target,:version,:policy,CAST(:before AS jsonb),:key)
                    """,scope,v("id",id,"run",run,"revision",revision,"sequence",++sequence,"action",step.action().name(),"evidence",step.evidence(),
                    "target",step.target(),"version",step.version(),"policy",step.policy().revision(),"before",json(step.before()),"key",UUID.randomUUID()));
        }
    }

    @Transactional
    public Map<String,Object> review(Scope scope,long id,String expected,Review review) {
        var request=request(scope,id,true);
        match(expected,number(request,"version"));
        var status=(String)request.get("status");
        String note=reason(review.reason());
        var plan=plan(scope,request);
        var steps=steps(scope,request);
        requirePlanRead(scope,steps);
        String next=switch (review.decision()) {
            case SUBMIT -> {
                if (!"DRAFT".equals(status) || number(request,"requester_id")!=db.actor()) throw conflict("Only the requester can submit this draft.");
                assertCurrentPlan(scope,request,steps);
                yield "SUBMITTED";
            }
            case APPROVE -> {
                if (!"SUBMITTED".equals(status)) throw conflict("Submit the current plan for review first.");
                if (numeric(plan,"risk")>=3 && number(request,"requester_id")==db.actor()) throw new AccessDeniedException("Independent review is required.");
                assertCurrentPlan(scope,request,steps);
                requireActor(scope,db.actor(),participantPermissions(APPROVE,steps));
                db.execute("""
                        INSERT INTO recovery.approval(tenant_id,warehouse_id,request_id,revision,digest,actor_id,reason,expires_at,correlation_id)
                        VALUES (:tenant_id,:warehouse_id,:id,:revision,:digest,:actor,:reason,clock_timestamp()+:seconds*interval '1 second',:correlation)
                        """,scope,v("id",id,"revision",request.get("revision"),"digest",plan.get("digest"),"actor",db.actor(),
                        "reason",note,"seconds",plan.get("approval_seconds"),"correlation",db.correlation()));
                yield "APPROVED";
            }
            case REJECT -> {
                if (!"SUBMITTED".equals(status)) throw conflict("Only submitted plans can be rejected.");
                yield "REJECTED";
            }
            case REQUEST_REVISION -> {
                if (!List.of("SUBMITTED","APPROVED").contains(status) || number(request,"next_step")!=1) throw conflict("The plan cannot be revised in this state.");
                yield "REVISION_REQUIRED";
            }
            case REVOKE -> {
                if (!"APPROVED".equals(status) || number(request,"next_step")!=1) throw conflict("Only unused approval can be revoked.");
                yield "REVOKED";
            }
            case CANCEL -> {
                if (!List.of("DRAFT","SUBMITTED","APPROVED").contains(status)) throw conflict("Finish or reconcile an active execution first.");
                yield number(request,"next_step")>1?"PARTIAL":"CANCELLED";
            }
            case EXPIRE -> {
                if (!"APPROVED".equals(status) || currentApproval(scope,request)) throw conflict("This approval has not expired.");
                yield number(request,"next_step")>1?"PARTIAL":"EXPIRED";
            }
        };
        return summary(transition(scope,request,next,review.decision().name(),v("reason",note)));
    }

    void assertCurrentPlan(Scope scope,Map<String,Object> request,List<Map<String,Object>> steps) {
        investigation(scope,number(request,"incident_id"),number(request,"investigation_id"));
        for (var row:steps) {
            if (number(row,"sequence")<number(request,"next_step")) continue;
            var action=action(row);
            if (policy(scope,action).revision()!=number(row,"policy_revision")) throw conflict("The recovery policy changed. Create a new plan revision.");
            if (evidenceTarget(scope,number(request,"investigation_id"),number(row,"evidence_id"),action)!=number(row,"target_id")) {
                throw conflict("The evidence no longer matches the target.");
            }
            var current=action.snapshot(db,scope,number(row,"target_id"),false);
            assertSnapshot(row,current);
        }
    }

    void assertSnapshot(Map<String,Object> step,Map<String,Object> current) {
        if (!before(step).equals(read(json(current)))) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,"The approved business snapshot changed.");
        }
        action(step).requireEligible(current);
    }

    Map<String,Object> detail(Scope scope,long id) {
        var request=request(scope,id,false);
        var steps=steps(scope,request);
        requirePlanRead(scope,steps);
        var plan=present(plan(scope,request));
        var approval=approval(scope,request);
        var checks=db.rows("SELECT *,after_state::text AS state_json FROM recovery.verification"+SCOPED+PLAN+"ORDER BY id DESC LIMIT 30",
                scope,key(request)).stream().map(this::renderCheck).toList();
        var results=db.rows("SELECT sequence,result::text AS result,created_at FROM recovery.receipt"+SCOPED+PLAN+"ORDER BY sequence",
                scope,key(request)).stream().map(row -> v("sequence",row.get("sequence"),"result",read((String)row.get("result")),"created_at",present(row).get("created_at"))).toList();
        return v("request",summary(request),"plan",plan,"steps",steps.stream().map(row -> {
            var result=present(row);result.put("before",before(row));result.remove("before_json");return result;
        }).toList(),"approval",approval==null?null:present(approval),"results",results,"verification",checks);
    }

    Map<String,Object> status(Scope scope,long id) {
        var request=request(scope,id,false);
        requirePlanRead(scope,steps(scope,request));
        var plan=plan(scope,request);
        var approval=approval(scope,request);
        return present(v("id",id,"status",request.get("status"),"incident_id",request.get("incident_id"),
                "revision",request.get("revision"),"next_step",request.get("next_step"),
                "risk",RecoveryAction.riskName((int)numeric(plan,"risk")),
                "approval_expires_at",approval==null?null:approval.get("expires_at")));
    }

    private Map<String,Object> renderCheck(Map<String,Object> row) {
        var result=present(row);result.remove("after_state");result.remove("state_json");
        result.put("after",read((String)row.get("state_json")));return result;
    }

    Map<String,Object> audit(Scope scope,long id) {
        var request=request(scope,id,false);
        requirePlanRead(scope,steps(scope,request));
        var args=v("id",id);
        var history=db.rows("SELECT id,revision,action,actor_id,detail::text AS payload,correlation_id,recorded_at FROM recovery.history"
                +SCOPED+" AND request_id=:id ORDER BY id DESC LIMIT 100",scope,args).stream().map(row -> {
            var result=present(row);result.remove("payload");result.put("detail",read((String)row.get("payload")));return result;
        }).toList();
        return v("history",history,"attempts",db.rows("SELECT id,revision,sequence,executor_id,correlation_id,started_at FROM recovery.attempt"
                +SCOPED+" AND request_id=:id ORDER BY started_at DESC LIMIT 50",scope,args).stream().map(OpsDatabase::present).toList());
    }

    Map<String,Object> request(Scope scope,long id,boolean locked) {
        return db.one("SELECT * FROM "+REQUEST+SCOPED+" AND id=:id"+(locked?" FOR UPDATE":""),scope,v("id",id),"Recovery request");
    }
    Map<String,Object> plan(Scope scope,Map<String,Object> request) {
        return db.one("SELECT * FROM recovery.plan"+SCOPED+PLAN,scope,key(request),"Recovery plan");
    }
    List<Map<String,Object>> steps(Scope scope,Map<String,Object> request) {
        return db.rows("SELECT sequence,action,evidence_id,target_id,target_version,policy_revision,before_state::text AS before_json,idempotency_key"
                +" FROM recovery.plan_step"+SCOPED+PLAN+"ORDER BY sequence",scope,key(request));
    }
    Map<String,Object> approval(Scope scope,Map<String,Object> request) {
        return db.optional("SELECT * FROM recovery.approval"+SCOPED+PLAN,scope,key(request));
    }
    boolean currentApproval(Scope scope,Map<String,Object> request) {
        return db.count("SELECT count(*) FROM recovery.approval"+SCOPED+PLAN+"AND expires_at>clock_timestamp()",scope,key(request))==1;
    }
    Map<String,Object> receipt(Scope scope,Map<String,Object> request,int sequence) {
        var parameters=key(request);parameters.put("sequence",sequence);
        var row=db.optional("SELECT result::text AS result FROM recovery.receipt"+SCOPED+PLAN+"AND sequence=:sequence",scope,parameters);
        return row==null?null:read((String)row.get("result"));
    }
    Map<String,Object> transition(Scope scope,Map<String,Object> request,String next,String action,Map<String,Object> context) {
        var before=(String)request.get("status");
        var changed=db.revise(REQUEST,scope,request,v("status",next,"claim",null,"lease_until",null));
        var detail=new java.util.LinkedHashMap<>(context);
        detail.put("from",before);detail.put("to",next);
        history(scope,changed,action,detail);
        db.audit("RECOVERY_TRANSITION","recovery_request",scope,v("id",request.get("id"),"status",before),v("id",request.get("id"),"status",next));
        return changed;
    }
    void history(Scope scope,Map<String,Object> request,String action,Map<String,?> detail) {
        db.execute("""
                INSERT INTO recovery.history(tenant_id,warehouse_id,request_id,revision,action,actor_id,detail,correlation_id)
                VALUES (:tenant_id,:warehouse_id,:id,:revision,:action,:actor,CAST(:detail AS jsonb),:correlation)
                """,scope,v("id",request.get("id"),"revision",request.get("revision"),"action",action,"actor",db.actor(),
                "detail",json(detail),"correlation",db.correlation()));
    }
    void requirePlanRead(Scope scope,List<Map<String,Object>> steps) {
        var permissions=new LinkedHashSet<String>();permissions.add("support.evidence");
        for (var row:steps) {
            permissions.add(action(row).read);
            if (action(row)==RecoveryAction.REPLAY_SHIPMENT_DELIVERY) permissions.add("shipping.read");
        }
        requireCurrent(scope,List.copyOf(permissions));
    }
    List<String> participantPermissions(String operation,List<Map<String,Object>> steps) {
        var permissions=new LinkedHashSet<>(List.of(READ,operation,"support.read","support.evidence"));
        for (var row:steps) {
            permissions.addAll(action(row).businessPermissions(before(row)));
            if (action(row)==RecoveryAction.REPLAY_SHIPMENT_DELIVERY) permissions.add("shipping.read");
        }
        return List.copyOf(permissions);
    }
    void requireCurrent(Scope scope,List<String> permissions) {
        permissions.forEach(permission->db.scope(scope.tenantId(),scope.warehouseId(),permission));
    }
    void requireActor(Scope scope,long actor,List<String> permissions) {
        var available=db.rows("""
                SELECT DISTINCT p.code FROM iam.user_profile u JOIN iam.user_role r ON r.user_id=u.id
                JOIN iam.role_permission rp ON rp.role_id=r.role_id JOIN iam.permission_master p ON p.id=rp.permission_id
                WHERE u.id=:actor AND u.enabled AND u.kind='PERSON' AND (NOT p.global_only OR r.scope='GLOBAL')
                  AND (r.scope='GLOBAL' OR r.tenant_id=:tenant_id AND (r.scope='TENANT' OR r.warehouse_id=:warehouse_id))
                """,scope,v("actor",actor)).stream().map(row->row.get("code")).toList();
        if (!available.containsAll(permissions)) throw new AccessDeniedException("A participant no longer has the required recovery and business grants.");
    }
    static Map<String,Object> key(Map<String,Object> request) {return v("id",request.get("id"),"revision",request.get("revision"));}
    static RecoveryAction action(Map<String,Object> step) {return RecoveryAction.valueOf((String)step.get("action"));}
    static Map<String,Object> summary(Map<String,Object> request) {
        var result=present(request);result.remove("claim");result.remove("lease_until");return result;
    }
    Map<String,Object> before(Map<String,Object> step) {return read((String)step.get("before_json"));}
    String json(Object data) {return mapper.writeValueAsString(data);}
    Map<String,Object> read(String data) {return mapper.readValue(data,JSON_MAP);}
    static String reason(String reason) {
        String safe=CopilotRedaction.text(reason,280);
        if (safe.isBlank()) throw invalid("Enter a reason for this action.");
        return safe;
    }
}
