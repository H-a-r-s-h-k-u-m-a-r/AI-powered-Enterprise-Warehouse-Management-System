package com.warehouseos.operations;

import java.util.UUID;
import com.warehouseos.iam.Scope;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.ObjectMapper;

public final class RecoveryDeliveryFixture {
    private RecoveryDeliveryFixture() {}

    public static long deliver(ApplicationContext context,long tenant,long company,long warehouse) throws InterruptedException {
        var parameters=context.getBean(ObjectMapper.class).createObjectNode();
        return context.getBean(OutboxWorker.class).run(new JobHandlers.Work(new Scope(tenant,company,warehouse),0,UUID.randomUUID(),parameters));
    }
}
