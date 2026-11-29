package com.warehouseos.operations;

import java.util.Map;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("local")
@Transactional(propagation=Propagation.MANDATORY)
public class ApprovedRecoveryOperations {
    private final JobCatalog jobs;
    private final IntegrationRecovery integration;

    ApprovedRecoveryOperations(JobCatalog jobs, IntegrationRecovery integration) {
        this.jobs = jobs;
        this.integration = integration;
    }

    public Map<String,Object> retryJob(long tenant, long warehouse, long execution, String revision, String reason) {
        return jobs.recovery(tenant,warehouse,execution,revision,new JobCatalog.Reason(reason,true),true);
    }

    public Map<String,Object> retryMessage(long tenant, long warehouse, long message, String revision, String reason) {
        return integration.replay(tenant,warehouse,message,revision,false,new JobCatalog.Reason(reason,true));
    }

    public Map<String,Object> replayDelivery(long tenant, long warehouse, long delivery, String revision, String reason) {
        return integration.replay(tenant,warehouse,delivery,revision,true,new JobCatalog.Reason(reason,true));
    }
}
