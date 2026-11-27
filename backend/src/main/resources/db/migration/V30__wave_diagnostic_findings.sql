CREATE VIEW wave.diagnostic_finding AS
WITH base AS (
    SELECT w.*, p.plan_version,p.outbound_policy_revision,p.planning_date,
           policy.revision AS policy_revision,p.strategy_id AS planned_strategy,p.policy_id AS planned_policy,
           p.template_id AS planned_template
      FROM wave.wave_header w LEFT JOIN wave.wave_plan p ON p.id=w.active_plan_id
      JOIN wave.release_policy policy ON policy.id=w.policy_id
), current_totals AS (
    SELECT tenant_id,warehouse_id,line_id,COALESCE(sum(quantity) FILTER (WHERE active),0) AS quantity
      FROM wave.allocation_result GROUP BY tenant_id,warehouse_id,line_id
), facts AS (
    SELECT (e.id<<5)+1 AS id,e.wave_id,NULL::bigint AS plan_id,e.id AS reference_id,
           'WAVE_PLANNING_FAILURE'::text AS diagnostic_code,e.detail::text AS detail,e.created_at AS observed_at,e.correlation_id
      FROM wave.wave_exception e WHERE e.diagnostic_code IN ('PLAN_INPUT_INVALID','NO_RELEASABLE_PLAN')
    UNION ALL
    SELECT (w.id<<5)+2,w.id,w.active_plan_id,w.active_plan_id,'STALE_WAVE_PLAN',
           'A configuration, demand or stock snapshot differs from the current plan.',w.updated_at,w.correlation_id
      FROM base w JOIN config.outbound_policy_effective o ON o.tenant_id=w.tenant_id AND o.warehouse_id=w.warehouse_id
      JOIN wave.allocation_strategy s ON s.id=w.strategy_id JOIN wave.release_policy rp ON rp.id=w.policy_id
      LEFT JOIN wave.wave_template wt ON wt.id=w.template_id
     WHERE w.active_plan_id IS NOT NULL AND w.status IN ('PLANNED','HELD','RELEASE_FAILED') AND (
         w.planned_strategy<>w.strategy_id OR w.planned_policy<>w.policy_id OR w.planned_template IS DISTINCT FROM w.template_id
         OR w.outbound_policy_revision<>o.revision OR w.planning_date<>(statement_timestamp() AT TIME ZONE o.time_zone)::date
         OR EXISTS (SELECT 1 FROM wave.allocation_strategy newer WHERE newer.tenant_id=w.tenant_id AND newer.warehouse_id=w.warehouse_id
                    AND newer.code=s.code AND newer.revision>s.revision)
         OR EXISTS (SELECT 1 FROM wave.release_policy newer WHERE newer.tenant_id=w.tenant_id AND newer.warehouse_id=w.warehouse_id
                    AND newer.code=rp.code AND newer.revision>rp.revision)
         OR EXISTS (SELECT 1 FROM wave.wave_template newer WHERE newer.tenant_id=w.tenant_id AND newer.warehouse_id=w.warehouse_id
                    AND newer.code=wt.code AND newer.revision>wt.revision)
         OR EXISTS (SELECT 1 FROM wave.plan_detail d JOIN outbound.outbound_order o ON o.id=d.order_id
              JOIN outbound.outbound_order_line l ON l.id=d.line_id
              LEFT JOIN outbound.order_fulfillment f ON f.tenant_id=d.tenant_id AND f.warehouse_id=d.warehouse_id AND f.line_id=d.line_id
             WHERE d.plan_id=w.active_plan_id AND (o.version<>d.order_version OR l.version<>d.line_version OR f.version IS DISTINCT FROM d.fulfillment_version))
         OR EXISTS (SELECT 1 FROM wave.allocation_candidate c JOIN inventory.position p ON p.id=c.balance_id
             WHERE c.plan_id=w.active_plan_id AND c.selected_quantity>0 AND (c.balance_version<>p.version
               OR c.observed_available<>p.allocatable_quantity))
     )
    UNION ALL
    SELECT (w.id<<5)+3,w.id,w.active_plan_id,w.id,'MISSING_WAVE_MEMBERSHIP',
           'The wave has no active selected lines.',w.updated_at,w.correlation_id
      FROM base w WHERE w.status<>'CANCELLED' AND NOT EXISTS (SELECT 1 FROM wave.wave_demand d WHERE d.wave_id=w.id AND d.active)
    UNION ALL
    SELECT (c.id<<5)+4,c.wave_id,c.plan_id,c.balance_id,'INVENTORY_UNAVAILABLE',
           concat('Physical stock remains at balance ',c.balance_id,'. Planned position reason: ',c.decision_code,'.'),c.created_at,c.correlation_id
      FROM wave.allocation_candidate c JOIN inventory.position p ON p.id=c.balance_id
      JOIN base w ON w.id=c.wave_id AND w.active_plan_id=c.plan_id
     WHERE w.status<>'CANCELLED' AND c.observed_available=0 AND p.quantity>0
    UNION ALL
    SELECT (s.id<<5)+5,s.wave_id,s.plan_id,s.id,'ALLOCATION_SHORTAGE',
           concat(s.quantity,' base units unallocated. ',s.shortage_code,'.'),s.created_at,s.correlation_id
      FROM wave.shortage s JOIN base w ON w.id=s.wave_id AND w.active_plan_id=s.plan_id WHERE w.status<>'CANCELLED'
    UNION ALL
    SELECT (c.id<<5)+6,c.wave_id,c.plan_id,c.balance_id,'INVALID_INVENTORY_CANDIDATE',
           c.decision_code,c.created_at,c.correlation_id
      FROM wave.allocation_candidate c JOIN base w ON w.id=c.wave_id AND w.active_plan_id=c.plan_id
     WHERE w.status<>'CANCELLED' AND c.decision_code NOT IN ('SELECTED','DEMAND_SATISFIED','SUPPLY_ALREADY_SELECTED')
    UNION ALL
    SELECT (a.id<<5)+7,a.wave_id,a.plan_id,a.reservation_id,'MISSING_RESERVATION',
           'Committed allocation has no live reservation for its unstarted pick.',a.created_at,a.correlation_id
      FROM wave.allocation_result a LEFT JOIN inventory.reservation r ON r.id=a.reservation_id
      LEFT JOIN wave.pick_detail p ON p.allocation_id=a.id LEFT JOIN task.work_task t ON t.id=p.task_id
     WHERE a.active AND (t.status='READY' OR t.id IS NULL)
       AND (r.id IS NULL OR r.status<>'ACTIVE' OR r.expires_at<=statement_timestamp() OR r.remaining_quantity<>a.quantity)
    UNION ALL
    SELECT (r.id<<5)+8,w.id,w.active_plan_id,r.id,'ORPHANED_RESERVATION',
           'A live wave reservation lacks its committed allocation.',r.created_at,h.correlation_id
      FROM inventory.reservation r JOIN inventory.demand_reference d ON d.id=r.demand_id AND d.source='WAVE'
      JOIN base w ON w.tenant_id=r.tenant_id AND w.warehouse_id=r.warehouse_id
        AND split_part(d.business_reference,':',2)=w.id::text
      LEFT JOIN LATERAL (SELECT correlation_id FROM inventory.reservation_history WHERE reservation_id=r.id ORDER BY id DESC LIMIT 1) h ON true
     WHERE r.status='ACTIVE' AND NOT EXISTS (SELECT 1 FROM wave.allocation_result a WHERE a.reservation_id=r.id AND a.active)
    UNION ALL
    SELECT (k.id<<5)+9,k.wave_id,w.active_plan_id,k.order_id,'DUPLICATE_EXECUTION_COMMITMENT',
           'The order has more than one open release request.',k.created_at,k.correlation_id
      FROM wave.order_commitment k JOIN base w ON w.id=k.wave_id
     WHERE k.active AND (SELECT count(*) FROM outbound.order_release_request r WHERE r.tenant_id=k.tenant_id
             AND r.warehouse_id=k.warehouse_id AND r.order_id=k.order_id AND r.status IN ('REQUESTED','RELEASED'))>1
    UNION ALL
    SELECT (a.id<<5)+10,a.wave_id,a.plan_id,a.id,'MISSING_PICK_TASK',
           'A live allocation has no pick task.',a.created_at,a.correlation_id
      FROM wave.allocation_result a LEFT JOIN wave.pick_detail d ON d.allocation_id=a.id
      LEFT JOIN task.work_task t ON t.id=d.task_id WHERE a.active AND (t.id IS NULL OR t.task_type<>'PICK')
    UNION ALL
    SELECT (r.id<<5)+11,r.wave_id,r.plan_id,r.id,'MISSING_RELEASE_EVENT',
           'The release has no matching durable wave.released confirmation.',r.created_at,r.correlation_id
      FROM wave.wave_release r WHERE NOT EXISTS (SELECT 1 FROM event.outbox_event e
        WHERE e.tenant_id=r.tenant_id AND e.warehouse_id=r.warehouse_id AND e.aggregate_type='wave'
          AND e.aggregate_id=r.wave_id AND e.event_type='wave.released' AND e.correlation_id=r.correlation_id)
    UNION ALL
    SELECT (a.id<<5)+12,a.wave_id,a.plan_id,a.line_id,'INCONSISTENT_FULFILLMENT',
           'Allocated line quantity disagrees with active committed wave results.',a.created_at,a.correlation_id
      FROM wave.allocation_result a JOIN current_totals x ON x.tenant_id=a.tenant_id AND x.warehouse_id=a.warehouse_id AND x.line_id=a.line_id
      LEFT JOIN outbound.order_fulfillment f ON f.tenant_id=a.tenant_id AND f.warehouse_id=a.warehouse_id AND f.line_id=a.line_id
     WHERE a.active AND (f.id IS NULL OR f.allocated_quantity<>x.quantity)
    UNION ALL
    SELECT (r.id<<5)+13,r.wave_id,r.plan_id,r.id,'REPLENISHMENT_REQUIRED',
           concat(r.reserve_quantity,' reserve base units can support a pick-face shortage.'),r.created_at,r.correlation_id
      FROM wave.replenishment_requirement r JOIN base w ON w.id=r.wave_id AND w.active_plan_id=r.plan_id
     WHERE w.status<>'CANCELLED'
)
SELECT f.id,w.tenant_id,w.warehouse_id,w.code AS wave_code,f.wave_id,f.plan_id,f.reference_id,f.diagnostic_code,f.detail,
       f.observed_at,COALESCE(f.correlation_id,w.correlation_id) AS correlation_id,w.policy_revision,
       w.outbound_policy_revision
  FROM facts f JOIN base w ON w.id=f.wave_id;

GRANT SELECT ON wave.diagnostic_finding TO warehouse_runtime;
