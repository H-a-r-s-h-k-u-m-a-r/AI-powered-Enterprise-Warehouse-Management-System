package com.warehouseos.operations;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import com.warehouseos.inbound.OpsDatabase;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.warehouseos.inbound.OpsDatabase.*;

@Service
@Profile("local")
class IntegrationRecovery {
    private final OpsDatabase db;
    IntegrationRecovery(OpsDatabase db) { this.db=db; }

    @Transactional
    public Map<String,Object> replay(long tenant,long warehouse,long id,String expected,boolean outbound,JobCatalog.Reason input) {
        var scope=db.scope(tenant,warehouse,"integration.replay");
        db.lock(scope);
        String table=outbound?OutboxDelivery.DELIVERY:InboundMailbox.MESSAGE;
        var before=db.one("SELECT * FROM "+table+" WHERE tenant_id=:tenant_id AND warehouse_id=:warehouse_id AND id=:id FOR UPDATE",
                scope,v("id",id),"Integration record");
        match(expected,number(before,"version"));
        String state=(String)before.get("status");
        if ("DEAD_LETTER".equals(state)) db.scope(tenant,warehouse,"integration.dead_letter");
        var changed=before;
        if (outbound && List.of("DEAD_LETTER","RETRY_WAIT","DELIVERED","ACKNOWLEDGED").contains(state)) {
            changed=db.revise(table,scope,before,v("status","QUEUED","confirmed_at",null,"last_error_code",null,
                    "available_at",JobCatalog.at(Instant.now()),"retry_count",0));
        } else if (!outbound && List.of("DEAD_LETTER","FAILED","RETRY_WAIT").contains(state)) {
            changed=db.revise(table,scope,before,v("status","RECEIVED","available_at",JobCatalog.at(Instant.now()),"error_code",null));
        } else if (outbound || !"PROCESSED".equals(state)) throw conflict("Wait until the current processing attempt is complete.");
        db.insert("integration.replay_history",scope,v("delivery_id",outbound?id:null,"message_id",outbound?null:id,
                "reason",input.reason().strip(),"actor_id",db.actor(),"correlation_id",db.correlation()));
        var summary=v("id",id,"status",changed.get("status"),"version",changed.get("version"));
        db.audit("REPLAY",outbound?"outbox_delivery":"integration_message",scope,v("id",id,"status",state),summary);
        return present(summary);
    }
}
