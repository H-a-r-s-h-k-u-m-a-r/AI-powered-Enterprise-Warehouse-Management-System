package com.warehouseos.support;

import java.util.Map;

import com.warehouseos.iam.Scope;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("local")
public class PredictionIncidentBridge {
    private final IncidentStore incidents;

    PredictionIncidentBridge(IncidentStore incidents) {
        this.incidents=incidents;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Map<String,Object> create(Scope scope,String category,long prediction,String model,boolean synthetic) {
        var authorized=incidents.scope(scope.tenantId(),scope.warehouseId(),IncidentStore.CREATE);
        String label=synthetic?"Synthetic":"Operational";
        return incidents.create(authorized,new IncidentStore.Draft(category,IncidentStore.Severity.MEDIUM,
                label+" intelligence review #"+prediction,
                "Review predictive evidence #"+prediction+" from model "+model+". Confirm the current warehouse facts through the incident investigation.",
                SupportSource.Origin.MANUAL,null,null,null,null,null,null));
    }
}
