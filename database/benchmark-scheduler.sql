\set ON_ERROR_STOP on
BEGIN;
SET LOCAL statement_timeout = '20s';
SET LOCAL lock_timeout = '2s';
DO $guard$
BEGIN
    IF current_database() <> 'warehouse_os_test' THEN
        RAISE EXCEPTION 'This benchmark requires warehouse_os_test';
    END IF;
END
$guard$;

WITH t AS (
    INSERT INTO tenant.tenant_master(code,name) VALUES ('PH19_SCHED_BENCH','Synthetic scheduler benchmark')
    RETURNING id
), c AS (
    INSERT INTO tenant.company_master(tenant_id,code,name) SELECT id,'BENCH','Benchmark company' FROM t
    RETURNING id,tenant_id
), w AS (
    INSERT INTO facility.warehouse_master(company_id,code,name) SELECT id,'BENCH','Benchmark warehouse' FROM c
    RETURNING id,company_id
), scope AS (
    INSERT INTO config.operating_warehouse(tenant_id,company_id,warehouse_id)
    SELECT c.tenant_id,c.id,w.id FROM w JOIN c ON c.id=w.company_id
    RETURNING tenant_id,warehouse_id
)
INSERT INTO scheduler.job_definition(tenant_id,warehouse_id,code,handler,timeout_seconds,grace_seconds)
SELECT tenant_id,warehouse_id,'BENCH_QUEUE','HEALTH_CHECK',15,60 FROM scope
RETURNING tenant_id AS benchmark_tenant, warehouse_id AS benchmark_warehouse, id AS benchmark_job
\gset

INSERT INTO scheduler.job_definition(tenant_id,warehouse_id,code,handler,timeout_seconds,grace_seconds)
SELECT :'benchmark_tenant'::bigint, :'benchmark_warehouse'::bigint,'BENCH_QUEUE_'||n,'HEALTH_CHECK',15,60
FROM generate_series(1,1199) n;

INSERT INTO scheduler.job_execution(tenant_id,warehouse_id,job_id,correlation_id,scheduled_at,available_at,grace_at,
                                    status,handler,parameters,priority,timeout_seconds,max_attempts,completed_at)
SELECT :'benchmark_tenant'::bigint, :'benchmark_warehouse'::bigint, jobs.id, gen_random_uuid(),
       statement_timestamp()-n*interval '1 second', statement_timestamp()-n*interval '1 second',
       statement_timestamp()+interval '1 minute',
       CASE WHEN n%10=0 THEN 'QUEUED' ELSE 'SUCCEEDED' END,'HEALTH_CHECK','{}'::jsonb,n%50+1,15,1,
       CASE WHEN n%10<>0 THEN statement_timestamp() END
FROM generate_series(1,12000) n JOIN (
    SELECT id,row_number() OVER(ORDER BY id) AS position FROM scheduler.job_definition
    WHERE tenant_id=:'benchmark_tenant'::bigint AND warehouse_id=:'benchmark_warehouse'::bigint
) jobs ON jobs.position=(n-1)/10+1;

-- Match the scheduler's priority/availability access pattern without taking work claims.
EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM scheduler.job_execution
WHERE status='QUEUED' AND available_at<=statement_timestamp() AND grace_at>statement_timestamp()
ORDER BY priority,available_at,id LIMIT 32;

CREATE TEMP TABLE queue_benchmark(sample integer, elapsed_ms double precision, candidates integer) ON COMMIT DROP;
DO $measure$
DECLARE
    started timestamptz;
    candidates integer;
BEGIN
    FOR sample IN 1..40 LOOP
        started := clock_timestamp();
        SELECT count(*) INTO candidates FROM (
            SELECT id FROM scheduler.job_execution
            WHERE status='QUEUED' AND available_at<=statement_timestamp() AND grace_at>statement_timestamp()
            ORDER BY priority,available_at,id LIMIT 32
        ) ready;
        INSERT INTO queue_benchmark VALUES (sample, extract(epoch FROM clock_timestamp()-started)*1000, candidates);
    END LOOP;
END
$measure$;

SELECT count(*) AS samples, min(candidates) AS minimum_candidates, max(candidates) AS maximum_candidates,
       round((percentile_cont(0.5) WITHIN GROUP(ORDER BY elapsed_ms))::numeric,3) AS median_ms,
       round((percentile_cont(0.95) WITHIN GROUP(ORDER BY elapsed_ms))::numeric,3) AS p95_ms,
       round((count(*)*1000/nullif(sum(elapsed_ms),0))::numeric,1) AS server_probe_rate_per_second
FROM queue_benchmark;
ROLLBACK;
