package com.warehouseos.operations;

import java.util.Map;
import java.util.UUID;
import com.warehouseos.iam.Scope;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class OperationalAlerts {
    private static final String ALERT="monitoring.alert";
    private final OpsDatabase db;

    OperationalAlerts(OpsDatabase db) { this.db=db; }

    @Transactional
    public void observe() {
        var findings=db.rows("""
                SELECT DISTINCT ON (tenant_id,warehouse_id,code,reference_type,reference_id) *
                FROM monitoring.operational_finding f
                WHERE NOT EXISTS (
                    SELECT 1 FROM monitoring.alert a WHERE (a.tenant_id,a.warehouse_id,a.code,a.reference_type,a.reference_id)
                      =(f.tenant_id,f.warehouse_id,f.code,f.reference_type,f.reference_id)
                    AND (a.status<>'RESOLVED' AND a.last_seen_at>statement_timestamp()-interval '1 minute'
                        OR a.status='RESOLVED' AND a.last_seen_at>=f.observed_at))
                ORDER BY tenant_id,warehouse_id,code,reference_type,reference_id,observed_at DESC LIMIT 100
                """,Scope.global(),Map.of());
        for (var finding:findings) {
            var scope=JobQueue.scopeOf(finding);
            var correlation=finding.get("correlation_id")==null?UUID.randomUUID():(UUID)finding.get("correlation_id");
            var alert=db.one("""
                    INSERT INTO monitoring.alert(tenant_id,warehouse_id,code,reference_type,reference_id,severity,status,correlation_id)
                    VALUES (:tenant_id,:warehouse_id,:code,:type,:reference,:severity,'OPEN',:correlation)
                    ON CONFLICT (tenant_id,warehouse_id,code,reference_type,reference_id) WHERE status<>'RESOLVED' DO UPDATE
                    SET occurrence_count=monitoring.alert.occurrence_count+1,last_seen_at=clock_timestamp(),version=monitoring.alert.version+1
                    RETURNING id,occurrence_count
                    """,scope,v("code",finding.get("code"),"type",finding.get("reference_type"),"reference",finding.get("reference_id"),
                    "severity",finding.get("severity"),"correlation",correlation),"Detected operational alert");
            if (number(alert,"occurrence_count")==1) history(scope,number(alert,"id"),"DETECTED",null,null,correlation);
        }
    }

    @Transactional
    public Map<String,Object> transition(long tenant,long warehouse,long id,String expected,boolean resolve,JobCatalog.Reason input) {
        var scope=db.scope(tenant,warehouse,"console.alert.manage");
        db.lock(scope);
        var before=db.find(ALERT,scope,id);
        match(expected,number(before,"version"));
        if ("RESOLVED".equals(before.get("status")) || !resolve && !"OPEN".equals(before.get("status"))) {
            throw conflict("The alert is already in this or a later state.");
        }
        var status=resolve?"RESOLVED":"ACKNOWLEDGED";
        var changed=db.revise(ALERT,scope,before,v("status",status,"owner_id",db.actor(),"last_seen_at",java.time.OffsetDateTime.now()));
        history(scope,id,status,db.actor(),input.reason().strip(),db.correlation());
        db.audit(status,"operational_alert",scope,before,changed);
        return present(changed);
    }

    private void history(Scope scope,long id,String action,Long actor,String reason,UUID correlation) {
        db.insert("monitoring.alert_history",scope,v("alert_id",id,"action",action,"actor_id",actor,"reason",reason,"correlation_id",correlation));
    }
}
