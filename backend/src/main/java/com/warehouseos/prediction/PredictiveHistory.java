package com.warehouseos.prediction;

final class PredictiveHistory {
    private PredictiveHistory() {}

    static final String WAVES="""
            WITH completed AS (
              SELECT r.id,(r.created_at AT TIME ZONE :zone)::date AS day,r.created_at, max(done.at) AS completed_at,
                   count(DISTINCT a.order_id) AS orders,count(DISTINCT a.line_id) AS lines,
                   count(*) AS tasks,sum(p.quantity) AS units,
                   (SELECT count(*) FROM wave.replenishment_requirement q WHERE
                      (q.tenant_id,q.warehouse_id,q.plan_id)=(r.tenant_id,r.warehouse_id,r.plan_id)) AS replenishments,
                   (SELECT count(*) FROM wave.shortage s WHERE
                      (s.tenant_id,s.warehouse_id,s.plan_id)=(r.tenant_id,r.warehouse_id,r.plan_id)) AS shortages
              FROM wave.wave_release r JOIN wave.allocation_result a
                ON (a.tenant_id,a.warehouse_id,a.wave_id,a.release_id)=(r.tenant_id,r.warehouse_id,r.wave_id,r.id)
              JOIN wave.pick_detail p ON (p.tenant_id,p.warehouse_id,p.wave_id,p.allocation_id,p.correlation_id)=
                (r.tenant_id,r.warehouse_id,r.wave_id,a.id,r.correlation_id)
              LEFT JOIN LATERAL (
                SELECT min(s.created_at) AS at FROM task.task_status_history s
                WHERE (s.tenant_id,s.warehouse_id,s.task_id)=(p.tenant_id,p.warehouse_id,p.task_id)
                 AND s.status='COMPLETED' AND s.created_at>r.created_at
                 AND s.created_at<=:cutoff AND s.created_at<CAST(CAST(:last AS date)+1 AS timestamp) AT TIME ZONE :zone
              ) done ON true
              WHERE r.tenant_id=:tenant_id AND r.warehouse_id=:warehouse_id
               AND r.created_at>=CAST(:first AS timestamp) AT TIME ZONE :zone
               AND r.created_at<CAST(CAST(:last AS date)+1 AS timestamp) AT TIME ZONE :zone AND r.created_at<=:cutoff
              GROUP BY r.id HAVING count(*)=count(done.at)
            ), numbered AS (
              SELECT completed.*,row_number() OVER (PARTITION BY day ORDER BY created_at,id) AS sample FROM completed
            )
            SELECT day,jsonb_agg(jsonb_build_object(
                'observed_at',created_at,'completed_at',completed_at,'business_date',day,
                'completion_business_date',(completed_at AT TIME ZONE :zone)::date,'workload',jsonb_build_object(
                'orders',orders,'lines',lines,'tasks',tasks,'units',units,'replenishments',replenishments,'shortages',shortages,
                'workers',1,'units_per_hour',45,'tasks_per_hour',28)) ORDER BY created_at,id)::text AS examples
              FROM numbered WHERE sample<=3 GROUP BY day ORDER BY day
            """;

    static final String OPERATIONS="""
            WITH dates AS (
                SELECT CAST(:first AS date)+n AS day FROM generate_series(0,CAST(:last AS date)-CAST(:first AS date)) n
            ), days AS (
                SELECT day,CAST(day AS timestamp) AT TIME ZONE :zone AS lo,
                       CAST(day+1 AS timestamp) AT TIME ZONE :zone AS hi FROM dates
            ), domain_events AS (
                SELECT (e.created_at AT TIME ZONE :zone)::date AS day,
                  count(*) FILTER (WHERE event_type='receipt.completed') AS receipts,
                  count(*) FILTER (WHERE event_type='inventory.changed') AS inventory_movements,
                  count(*) FILTER (WHERE event_type='outbound.order.created') AS order_volume,
                  count(*) FILTER (WHERE event_type IN ('wave.planned','wave.replanned')) AS wave_plans,
                  count(*) FILTER (WHERE event_type='wave.released') AS wave_releases,
                  count(*) FILTER (WHERE event_type='allocation.shortage.detected') AS shortage_lines,
                  count(*) FILTER (WHERE event_type='replenishment.completed') AS replenishments,
                  count(*) FILTER (WHERE event_type='pick.task.created') AS pick_tasks,
                  count(*) FILTER (WHERE event_type='carton.packed') AS packing_scans,
                  count(*) FILTER (WHERE event_type='carton.staged') AS cartons_staged,
                  count(*) FILTER (WHERE event_type='shipment.confirmed') AS shipments,
                  count(*) FILTER (WHERE event_type='trailer.dispatched') AS dispatches
                  FROM event.outbox_event e WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id
                   AND e.created_at>=(SELECT min(lo) FROM days) AND e.created_at<(SELECT max(hi) FROM days) AND e.created_at<=:cutoff
                 GROUP BY 1
            ), coverage AS (
                SELECT (min(e.created_at) AT TIME ZONE :zone)::date AS earliest
                  FROM event.outbox_event e WHERE e.tenant_id=:tenant_id AND e.warehouse_id=:warehouse_id AND e.created_at<=:cutoff
            )
            SELECT d.day,jsonb_build_object(
                'receipts',CASE WHEN d.day>c.earliest THEN COALESCE(m.receipts,0) END,
                'inventory_movements',CASE WHEN d.day>c.earliest THEN COALESCE(m.inventory_movements,0) END,
                'order_volume',CASE WHEN d.day>c.earliest THEN COALESCE(m.order_volume,0) END,
                'wave_plans',CASE WHEN d.day>c.earliest THEN COALESCE(m.wave_plans,0) END,
                'wave_releases',CASE WHEN d.day>c.earliest THEN COALESCE(m.wave_releases,0) END,
                'shortage_lines',CASE WHEN d.day>c.earliest THEN COALESCE(m.shortage_lines,0) END,
                'replenishments',CASE WHEN d.day>c.earliest THEN COALESCE(m.replenishments,0) END,
                'pick_tasks',CASE WHEN d.day>c.earliest THEN COALESCE(m.pick_tasks,0) END,
                'packing_scans',CASE WHEN d.day>c.earliest THEN COALESCE(m.packing_scans,0) END,
                'cartons_staged',CASE WHEN d.day>c.earliest THEN COALESCE(m.cartons_staged,0) END,
                'shipments',CASE WHEN d.day>c.earliest THEN COALESCE(m.shipments,0) END,
                'dispatches',CASE WHEN d.day>c.earliest THEN COALESCE(m.dispatches,0) END,
                'inventory_snapshot_positions',stock.positions,
                'job_duration_seconds',jobs.duration,'job_failure_rate',jobs.failure_rate,'queue_age_seconds',jobs.queue_age,
                'integration_failures',integrator.failures,'retry_count',integrator.retries,
                'integration_backlog',inbox.pending,'outbox_backlog',outbox.pending,
                'delivery_latency_seconds',delivery.latency,'delivery_attempts',delivery.attempts,
                'heartbeat_failures',health.heartbeat_failures
            )::text AS features
            FROM days d CROSS JOIN coverage c LEFT JOIN domain_events m USING(day)
            LEFT JOIN LATERAL (
                SELECT (SELECT count(*) FROM inventory.snapshot_line l WHERE
                    (l.tenant_id,l.warehouse_id,l.snapshot_id)=(s.tenant_id,s.warehouse_id,s.id)) AS positions
                  FROM inventory.stock_snapshot s WHERE s.tenant_id=:tenant_id AND s.warehouse_id=:warehouse_id
                   AND s.captured_at>=d.lo AND s.captured_at<d.hi AND s.captured_at<=:cutoff
                ORDER BY s.captured_at DESC,s.id DESC LIMIT 1
            ) stock ON true
            LEFT JOIN LATERAL (
                SELECT round(avg(EXTRACT(epoch FROM (a.finished_at-a.started_at))),3) AS duration,
                    count(*) FILTER (WHERE a.status IN ('FAILED','STALE','TIMED_OUT'))::numeric/NULLIF(count(*),0) AS failure_rate,
                    round(avg(greatest(0,EXTRACT(epoch FROM (a.started_at-e.scheduled_at))))
                        FILTER(WHERE a.attempt_number=1),3) AS queue_age
                  FROM scheduler.job_attempt a JOIN scheduler.job_execution e
                    ON (e.tenant_id,e.warehouse_id,e.id)=(a.tenant_id,a.warehouse_id,a.execution_id)
                 WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id
                  AND a.finished_at>=d.lo AND a.finished_at<d.hi AND a.finished_at<=:cutoff
            ) jobs ON true
            LEFT JOIN LATERAL (
                SELECT CASE WHEN d.day>c.earliest OR count(*)>0 THEN count(*) FILTER (WHERE a.status IN ('FAILED','STALE')) END AS failures,
                       CASE WHEN d.day>c.earliest OR count(*)>0 THEN count(*) FILTER (WHERE a.attempt_number>1) END AS retries
                FROM integration.message_attempt a WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id
                 AND a.finished_at>=d.lo AND a.finished_at<d.hi AND a.finished_at<=:cutoff
            ) integrator ON true
            LEFT JOIN LATERAL (
                SELECT CASE WHEN d.day>c.earliest OR count(*)>0 THEN count(*) FILTER (WHERE NOT EXISTS (
                    SELECT 1 FROM integration.message_attempt a WHERE
                     (a.tenant_id,a.warehouse_id,a.message_id)=(i.tenant_id,i.warehouse_id,i.id)
                       AND a.status='PROCESSED' AND a.finished_at<d.hi AND a.finished_at<=:cutoff)) END AS pending
                FROM integration.message i WHERE i.tenant_id=:tenant_id AND i.warehouse_id=:warehouse_id
                   AND i.created_at<d.hi AND i.created_at<=:cutoff
            ) inbox ON true
            LEFT JOIN LATERAL (
                SELECT CASE WHEN d.day>c.earliest OR count(*)>0 THEN count(*) FILTER (WHERE NOT EXISTS (
                    SELECT 1 FROM event.delivery_attempt a WHERE
                     (a.tenant_id,a.warehouse_id,a.delivery_id)=(o.tenant_id,o.warehouse_id,o.id)
                       AND a.status IN ('ACKNOWLEDGED','DELIVERED') AND a.finished_at<d.hi AND a.finished_at<=:cutoff)) END AS pending
                FROM event.outbox_delivery o WHERE o.tenant_id=:tenant_id AND o.warehouse_id=:warehouse_id
                   AND o.created_at<d.hi AND o.created_at<=:cutoff
            ) outbox ON true
            LEFT JOIN LATERAL (
                SELECT round(avg(extract(epoch FROM (a.finished_at-o.created_at)))
                            FILTER (WHERE a.status IN ('ACKNOWLEDGED','DELIVERED')),3) AS latency,
                       CASE WHEN d.day>c.earliest OR count(*)>0 THEN count(*) END AS attempts
                  FROM event.delivery_attempt a JOIN event.outbox_delivery o
                    ON (o.tenant_id,o.warehouse_id,o.id)=(a.tenant_id,a.warehouse_id,a.delivery_id)
                 WHERE a.tenant_id=:tenant_id AND a.warehouse_id=:warehouse_id
                   AND a.finished_at>=d.lo AND a.finished_at<d.hi AND a.finished_at<=:cutoff
            ) delivery ON true
            LEFT JOIN LATERAL (
                SELECT CASE WHEN count(*)>0 THEN count(*) FILTER (WHERE h.status='FAIL') END AS heartbeat_failures
                  FROM monitoring.health_result h WHERE h.tenant_id=:tenant_id AND h.warehouse_id=:warehouse_id
                   AND h.observed_at>=d.lo AND h.observed_at<d.hi AND h.observed_at<=:cutoff AND h.check_code='HOST_HEARTBEAT'
            ) health ON true
            ORDER BY d.day
            """;
}
