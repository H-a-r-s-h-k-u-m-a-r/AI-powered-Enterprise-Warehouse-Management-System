CREATE INDEX outbound_order_history_event_idx ON outbound.order_status_history(tenant_id,warehouse_id,order_id,correlation_id)
    WHERE line_id IS NULL;
CREATE INDEX outbound_confirmation_lookup_idx ON event.outbox_event(tenant_id,warehouse_id,aggregate_type,aggregate_id,event_type,correlation_id)
    WHERE aggregate_type='outbound_order';

CREATE VIEW outbound.diagnostic_finding AS
WITH scope_order AS (
    SELECT o.*,p.revision AS policy_revision,p.require_route,p.planning_days,p.late_ship_action,p.age_warning_days,
           (statement_timestamp() AT TIME ZONE p.time_zone)::date AS planning_date,
           (o.created_at AT TIME ZONE p.time_zone)::date AS opened_date
      FROM outbound.outbound_order o JOIN config.outbound_policy_effective p
      ON p.tenant_id=o.tenant_id AND p.warehouse_id=o.warehouse_id
), expected AS (
    SELECT h.id,h.tenant_id,h.warehouse_id,h.order_id,h.reason_code_id,h.correlation_id,h.created_at,
      CASE h.action WHEN 'CREATE' THEN 'outbound.order.created' WHEN 'VALIDATE' THEN 'outbound.order.validated'
        WHEN 'AMEND' THEN 'outbound.order.updated' WHEN 'HOLD' THEN 'outbound.order.held'
        WHEN 'RELEASE_HOLD' THEN 'outbound.order.hold.released' WHEN 'CANCEL' THEN 'outbound.order.cancelled'
        WHEN 'SPLIT' THEN 'outbound.order.split' WHEN 'BACKORDER' THEN 'outbound.order.backordered'
        WHEN 'REOPEN_BACKORDER' THEN 'outbound.order.updated' WHEN 'OPEN_EXCEPTION' THEN 'outbound.order.updated'
        WHEN 'RESOLVE_EXCEPTION' THEN 'outbound.order.updated' END AS event_type
      FROM outbound.order_status_history h WHERE h.line_id IS NULL
), evaluations AS (
    SELECT e.*,
        lag(eligible) OVER evaluations_by_order AS prior_eligible,
        lag(policy_revision) OVER evaluations_by_order AS prior_policy,
        lag(decisions) OVER evaluations_by_order AS prior_decisions
      FROM outbound.order_eligibility_result e
      WINDOW evaluations_by_order AS (PARTITION BY tenant_id,warehouse_id,order_id ORDER BY id)
)
SELECT (o.id<<5)+1 AS id,o.tenant_id,o.warehouse_id,o.id AS order_id,NULL::bigint AS line_id,o.code AS order_code,
       COALESCE(o.external_reference,o.code)::text AS business_reference,'ORDER_MISSING_FROM_PLANNER'::text AS diagnostic_code,
       'Open demand is missing a current eligible preview for this order revision, policy and warehouse day.'::text AS detail,
       o.policy_revision,o.updated_at AS observed_at,COALESCE(e.correlation_id,o.correlation_id) AS correlation_id,
       NULL::bigint AS reason_code_id,'outbound.diagnostics'::text AS rule_permission
  FROM scope_order o LEFT JOIN LATERAL (SELECT * FROM outbound.order_eligibility_result e
      WHERE e.order_id=o.id ORDER BY e.id DESC LIMIT 1) e ON true
 WHERE o.status='OPEN' AND (e.id IS NULL OR NOT e.eligible OR e.order_version<>o.version
       OR e.policy_revision<>o.policy_revision OR e.planning_date<>o.planning_date)
UNION ALL
SELECT (l.id<<5)+2,o.tenant_id,o.warehouse_id,o.id,l.id,o.code,COALESCE(o.external_reference,o.code),'INVALID_ITEM_CONFIGURATION',
       concat('No active warehouse assignment for ',l.item_code,'.'),o.policy_revision,l.created_at,l.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o JOIN outbound.outbound_order_line l ON l.order_id=o.id
 WHERE o.status IN ('DRAFT','OPEN') AND l.status IN ('DRAFT','OPEN','BACKORDERED')
   AND NOT EXISTS (SELECT 1 FROM master.item_master i JOIN master.item_warehouse w ON w.tenant_id=i.tenant_id AND w.item_id=i.id
     WHERE i.tenant_id=o.tenant_id AND i.id=l.item_id AND i.status='ACTIVE' AND w.warehouse_id=o.warehouse_id AND w.status='ACTIVE')
UNION ALL
SELECT (l.id<<5)+3,o.tenant_id,o.warehouse_id,o.id,l.id,o.code,COALESCE(o.external_reference,o.code),'INVALID_UOM_CONVERSION',
       concat('Current conversion is unavailable for ',l.item_code,' ',l.requested_uom,'.'),
       o.policy_revision,l.created_at,l.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o JOIN outbound.outbound_order_line l ON l.order_id=o.id JOIN master.item_master i ON i.id=l.item_id
 WHERE o.status IN ('DRAFT','OPEN') AND l.status IN ('DRAFT','OPEN','BACKORDERED')
   AND (i.base_uom<>l.base_uom OR l.requested_uom<>l.base_uom AND NOT EXISTS (
       SELECT 1 FROM master.item_uom u WHERE u.tenant_id=l.tenant_id AND u.item_id=l.item_id AND u.code=l.requested_uom
        AND u.status='ACTIVE' AND u.base_factor>0))
UNION ALL
SELECT (o.id<<5)+4,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'MISSING_ROUTE',
       'An active route matching the destination is required.',o.policy_revision,o.updated_at,o.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o WHERE o.status IN ('DRAFT','OPEN') AND ((o.require_route AND o.route_id IS NULL)
      OR (o.route_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM master.route_master r
          WHERE r.tenant_id=o.tenant_id AND r.id=o.route_id AND r.status='ACTIVE' AND r.destination_address_id=o.destination_address_id)))
UNION ALL
SELECT (h.id<<5)+5,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'ACTIVE_ORDER_HOLD',
       'The order has an active operational hold.',o.policy_revision,h.created_at,h.correlation_id,h.reason_code_id,'outbound.diagnostics'
  FROM scope_order o JOIN outbound.order_hold h ON h.order_id=o.id WHERE h.released_at IS NULL
UNION ALL
SELECT (o.id<<5)+6,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'AGED_OPEN_ORDER',
       concat(o.planning_date-o.opened_date,' warehouse days since intake.'),o.policy_revision,o.created_at,o.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o WHERE o.status='OPEN' AND o.planning_date-o.opened_date>=o.age_warning_days
UNION ALL
SELECT (r.id<<5)+7,r.tenant_id,r.warehouse_id,r.order_id,NULL,NULL,COALESCE(r.external_reference,b.control_reference),
       'FAILED_IMPORT',COALESCE(e.diagnostic_code,'IMPORT_FAILED'),p.revision,COALESCE(e.created_at,r.created_at),
       COALESCE(e.correlation_id,r.correlation_id),NULL,'outbound.import'
  FROM outbound.order_import_record r JOIN outbound.order_import_batch b ON b.id=r.batch_id
  JOIN config.outbound_policy_effective p ON p.tenant_id=r.tenant_id AND p.warehouse_id=r.warehouse_id
  LEFT JOIN LATERAL (SELECT * FROM outbound.order_import_error e WHERE e.record_id=r.id ORDER BY id DESC LIMIT 1) e ON true
 WHERE r.status='FAILED'
UNION ALL
SELECT (r.id<<5)+8,r.tenant_id,r.warehouse_id,r.order_id,NULL,o.code,COALESCE(r.external_reference,b.control_reference),
       'DUPLICATE_EXTERNAL_ORDER',CASE WHEN r.status='DUPLICATE' THEN 'Identical source payload was replayed.'
          ELSE 'Conflicting payload was rejected without changing the accepted order.' END,
       p.revision,COALESCE(e.created_at,r.created_at),COALESCE(e.correlation_id,r.correlation_id),NULL,'outbound.import'
  FROM outbound.order_import_record r JOIN outbound.order_import_batch b ON b.id=r.batch_id
  JOIN config.outbound_policy_effective p ON p.tenant_id=r.tenant_id AND p.warehouse_id=r.warehouse_id
  LEFT JOIN outbound.outbound_order o ON o.id=r.order_id
  LEFT JOIN LATERAL (SELECT * FROM outbound.order_import_error e WHERE e.record_id=r.id ORDER BY id DESC LIMIT 1) e ON true
 WHERE r.status='DUPLICATE' OR (r.status='FAILED' AND e.diagnostic_code='CONFLICTING_EXTERNAL_ORDER')
UNION ALL
SELECT (o.id<<5)+9,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'OUTSIDE_PLANNING_WINDOW',
       concat('Warehouse planning date is ',o.planning_date,' with horizon ',o.planning_days,' days.'),
       o.policy_revision,o.updated_at,o.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o WHERE o.status='OPEN' AND (o.requested_ship_date>o.planning_date+o.planning_days
       OR (o.late_ship_date<o.planning_date AND o.late_ship_action='BLOCK'))
UNION ALL
SELECT (l.id<<5)+10,o.tenant_id,o.warehouse_id,o.id,l.id,o.code,COALESCE(o.external_reference,o.code),'INCONSISTENT_FULFILLMENT',
       'Fulfillment is missing or disagrees with line quantity and its demand disposition.',o.policy_revision,l.created_at,l.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o JOIN outbound.outbound_order_line l ON l.order_id=o.id
  LEFT JOIN outbound.order_fulfillment f ON f.line_id=l.id
  LEFT JOIN outbound.order_backorder b ON b.line_id=l.id AND b.status='OPEN'
 WHERE f.id IS NULL OR f.ordered_quantity<>l.ordered_quantity OR f.packed_quantity>f.picked_quantity
    OR f.shipped_quantity>f.packed_quantity OR f.picked_quantity>f.allocated_quantity
    OR f.planned_quantity+f.allocated_quantity+f.cancelled_quantity+f.split_quantity+COALESCE(b.quantity,0)>f.ordered_quantity
UNION ALL
SELECT (h.id<<5)+11,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'MISSING_OUTBOX_EVENT',
       h.event_type,o.policy_revision,h.created_at,h.correlation_id,h.reason_code_id,'outbound.diagnostics'
  FROM expected h JOIN scope_order o ON o.id=h.order_id
 WHERE h.event_type IS NOT NULL AND NOT EXISTS (SELECT 1 FROM event.outbox_event e
   WHERE e.tenant_id=h.tenant_id AND e.warehouse_id=h.warehouse_id AND e.aggregate_type='outbound_order'
     AND e.aggregate_id=h.order_id AND e.correlation_id=h.correlation_id AND e.event_type=h.event_type)
UNION ALL
SELECT (o.id<<5)+12,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,o.external_reference,'MISSING_OUTBOX_EVENT',
       'outbound.order.imported',o.policy_revision,o.created_at,o.correlation_id,NULL,'outbound.diagnostics'
  FROM scope_order o WHERE o.source_system IN ('RMS','OMS','ERP') AND NOT EXISTS (
   SELECT 1 FROM event.outbox_event e WHERE e.tenant_id=o.tenant_id AND e.warehouse_id=o.warehouse_id
     AND e.aggregate_type='outbound_order' AND e.aggregate_id=o.id AND e.correlation_id=o.correlation_id
     AND e.event_type='outbound.order.imported')
UNION ALL
SELECT (e.id<<5)+13,o.tenant_id,o.warehouse_id,o.id,NULL,o.code,COALESCE(o.external_reference,o.code),'MISSING_OUTBOX_EVENT',
       'outbound.order.eligibility.changed',e.policy_revision,e.created_at,e.correlation_id,NULL,'outbound.diagnostics'
  FROM evaluations e JOIN scope_order o ON o.id=e.order_id
 WHERE (e.eligible IS DISTINCT FROM e.prior_eligible OR e.policy_revision IS DISTINCT FROM e.prior_policy
        OR e.decisions IS DISTINCT FROM e.prior_decisions)
   AND NOT EXISTS (SELECT 1 FROM event.outbox_event event WHERE event.tenant_id=e.tenant_id AND event.warehouse_id=e.warehouse_id
       AND event.aggregate_type='outbound_order' AND event.aggregate_id=e.order_id AND event.correlation_id=e.correlation_id
       AND event.event_type='outbound.order.eligibility.changed');

GRANT SELECT ON outbound.diagnostic_finding TO warehouse_runtime;
