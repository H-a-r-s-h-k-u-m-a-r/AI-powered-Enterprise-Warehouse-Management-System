package com.warehouseos.operations;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
@ConditionalOnProperty(name="warehouse.operations.worker-enabled",havingValue="true")
class JobWorker {
    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
    private static final long DRAIN_MILLIS = 15_000;
    private static final long INTERRUPTION_MILLIS = 2_000;

    @Configuration(proxyBeanMethods=false)
    @Profile("local")
    @ConditionalOnProperty(name="warehouse.operations.worker-enabled",havingValue="true")
    @EnableScheduling
    static class Scheduling {}

    private final JobQueue queue;
    private final JobHandlers handlers;
    private final OperationalAlerts alerts;
    private final String host;
    private final ExecutorService executor=Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("warehouse-operations").factory());
    private Work active;
    private volatile boolean draining;

    private static class Work {
        final JobQueue.Claim claim;
        volatile boolean done;
        Thread thread;
        boolean interruptRequested;
        Work(JobQueue.Claim claim) { this.claim=claim; }
        synchronized void attach() {
            thread=Thread.currentThread();
            if (interruptRequested) thread.interrupt();
        }
        synchronized void interrupt() {
            if (interruptRequested || done) return;
            interruptRequested=true;
            if (thread!=null) thread.interrupt();
        }
        synchronized void detach() { thread=null; }
    }

    JobWorker(JobQueue queue,JobHandlers handlers,OperationalAlerts alerts,@Value("${warehouse.operations.host-code:LOCAL}") String host) {
        this.queue=queue;
        this.handlers=handlers;
        this.alerts=alerts;
        this.host=JobCatalog.identifier(host);
    }

    @Scheduled(fixedDelay=15000)
    void monitor() {
        if (!draining) alerts.observe();
    }

    @Scheduled(fixedDelayString="${warehouse.operations.poll-millis:1000}")
    synchronized void tick() {
        if (draining) return;
        var now=Instant.now();
        queue.heartbeat(host);
        if (active!=null && !active.done) {
            var status=queue.keepAlive(active.claim,now);
            if (!"RUNNING".equals(status) || !active.claim.deadline().isAfter(now)) active.interrupt();
        } else active=null;
        queue.recoverExpired(now);
        queue.enqueueDue(now);
        if (active==null) {
            var claimed=queue.claim(host,Instant.now());
            if (claimed!=null) {
                var work=new Work(claimed);
                active=work;
                executor.submit(() -> run(work));
            }
        }
    }

    private void run(Work work) {
        var claim=work.claim;
        work.attach();
        try {
            String status,code;
            Long count=null;
            try {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                count=handlers.get(claim.handler()).run(new JobHandlers.Work(claim.scope(),claim.execution(),claim.correlation(),claim.parameters()));
                status="SUCCEEDED";
                code="HANDLER_COMPLETED";
            } catch (InterruptedException interrupted) {
                status="FAILED";
                code="INTERRUPTED";
            } catch (RuntimeException unavailable) {
                status="FAILED";
                code="HANDLER_FAILED";
            }
            work.detach();
            Thread.interrupted();
            queue.finish(claim,status,code,count,Instant.now());
        } finally {
            work.done=true;
        }
    }

    @PreDestroy
    void close() {
        Work current;
        synchronized (this) {
            if (draining) return;
            draining = true;
            current = active;
            executor.shutdown();
        }
        if (current == null) return;
        long beforeDeadline = Duration.between(Instant.now(), current.claim.deadline()).toMillis();
        try {
            if (executor.awaitTermination(Math.clamp(beforeDeadline, 0, DRAIN_MILLIS), TimeUnit.MILLISECONDS)) return;
            current.interrupt();
            if (!executor.awaitTermination(INTERRUPTION_MILLIS, TimeUnit.MILLISECONDS)) {
                log.warn("Scheduler execution {} did not drain. An expired lease can be recovered by the scheduler.",
                        current.claim.execution());
            }
        } catch (InterruptedException interrupted) {
            current.interrupt();
            Thread.currentThread().interrupt();
        }
    }
}
