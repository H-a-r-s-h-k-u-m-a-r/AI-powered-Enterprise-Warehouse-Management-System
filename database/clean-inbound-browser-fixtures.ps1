# Removes dedicated inbound-through-dispatch and Console browser tenants and unassigned generated browser roles.
param(
    [string]$PostgresBin = (Join-Path $env:ProgramFiles 'PostgreSQL\18\bin'),
    [ValidatePattern('^(?:DEMO_[A-F0-9]{8})?$')][string]$DemoTenantCode = ''
)

$ErrorActionPreference = 'Stop'
if ($env:WAREHOUSE_DB_URL -notmatch '^jdbc:postgresql://127\.0\.0\.1:(?<port>[0-9]+)/warehouse_os_test$') {
    throw 'Set the dedicated WarehouseOS test database using local-postgres.ps1 -TestDatabase.'
}
$port = $Matches.port
if ($env:WAREHOUSE_MIGRATION_USER -ne 'warehouse_app' -or -not $env:WAREHOUSE_MIGRATION_PASSWORD) {
    throw 'Load the local test database migration credentials.'
}
$previous = $env:PGPASSWORD
try {
    $env:PGPASSWORD = $env:WAREHOUSE_MIGRATION_PASSWORD
    @'
BEGIN;
DO $guard$
BEGIN
    IF current_database() <> 'warehouse_os_test' THEN
        RAISE EXCEPTION 'Browser fixture cleanup requires warehouse_os_test';
    END IF;
END
$guard$;
CREATE TEMP TABLE inbound_browser_tenant ON COMMIT DROP AS
SELECT id FROM tenant.tenant_master WHERE
    (:'demo_code'='' AND code ~ '^IN_E2E_[A-F0-9]{8}$' AND name IN ('Inbound verification tenant','Console verification tenant'))
    OR (:'demo_code' ~ '^DEMO_[A-F0-9]{8}$' AND code=:'demo_code' AND name='WarehouseOS synthetic demo '||:'demo_code');
DO $drain$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND usename='warehouse_runtime') THEN
        RAISE EXCEPTION 'Stop the isolated backend and verification workers before removing fixture records';
    END IF;
END
$drain$;
DO $settings$
BEGIN
    IF to_regclass('config.setting_target') IS NOT NULL THEN
        DELETE FROM config.setting_revision WHERE target_id IN (
            SELECT id FROM config.setting_target WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)
        );
        DELETE FROM config.setting_target WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('config.policy_draft') IS NOT NULL THEN
        DELETE FROM config.policy_draft WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$settings$;
DELETE FROM iam.role_master r WHERE r.code ~ '^E2E_[A-F0-9]{8}$'
    AND :'demo_code'=''
    AND r.name IN ('Browser operator','Browser auditor') AND NOT r.system_role AND r.scope='WAREHOUSE'
    AND NOT EXISTS (SELECT 1 FROM iam.user_role grant_record WHERE grant_record.role_id=r.id);
DELETE FROM iam.role_master r WHERE r.code ~ '^APPROVER_[A-F0-9]{8}$'
    AND :'demo_code'=''
    AND r.name='Inventory approver' AND NOT r.system_role AND r.scope='TENANT'
    AND NOT EXISTS (SELECT 1 FROM iam.user_role grant_record WHERE grant_record.role_id=r.id)
    AND ARRAY (
        SELECT permission.code::text FROM iam.role_permission link
        JOIN iam.permission_master permission ON permission.id=link.permission_id
        WHERE link.role_id=r.id ORDER BY permission.code
    ) = ARRAY['inventory.approve'];
DO $automation$
DECLARE
    fixture_table regclass;
BEGIN
    IF to_regclass('automation.controller') IS NOT NULL THEN
        FOREACH fixture_table IN ARRAY ARRAY['automation.exception','automation.pick_application',
            'automation.acknowledgement','automation.device_event','automation.command_attempt','automation.command_history',
            'automation.command','automation.connection_session','automation.routing_rule','automation.device_address',
            'automation.station','automation.adapter_configuration','automation.controller']::regclass[]
        LOOP
            EXECUTE format('DELETE FROM %s WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)',fixture_table);
        END LOOP;
    END IF;
END
$automation$;
DO $prediction$
DECLARE
    fixture_table regclass;
BEGIN
    IF to_regclass('prediction.incident_evidence') IS NOT NULL THEN
        FOREACH fixture_table IN ARRAY ARRAY['prediction.incident_evidence','prediction.feedback','prediction.serving_observation',
            'prediction.optimization_result','prediction.optimization_scenario','prediction.forecast','prediction.prediction',
            'prediction.model_state','prediction.model_candidate','prediction.evaluation_result','prediction.training_run',
            'prediction.feature_snapshot','prediction.dataset']::regclass[]
        LOOP
            EXECUTE format('DELETE FROM %s WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)',fixture_table);
        END LOOP;
    END IF;
END
$prediction$;
DO $recovery$
DECLARE
    fixture_table regclass;
BEGIN
    IF to_regclass('recovery.request') IS NOT NULL THEN
        FOREACH fixture_table IN ARRAY ARRAY['recovery.verification','recovery.receipt','recovery.attempt','recovery.approval',
            'recovery.history','recovery.plan_step','recovery.plan','recovery.suggestion','recovery.request','recovery.policy']::regclass[]
        LOOP
            EXECUTE format('DELETE FROM %s WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)',fixture_table);
        END LOOP;
    END IF;
END
$recovery$;
DO $support$
DECLARE
    fixture_table regclass;
BEGIN
    IF to_regclass('support.feedback') IS NOT NULL THEN
        DELETE FROM support.feedback WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('support.incident') IS NOT NULL THEN
        FOREACH fixture_table IN ARRAY ARRAY['support.assessment_evidence','support.assessment','support.evidence',
            'support.investigation_report','support.investigation_step','support.investigation','support.timeline',
            'support.incident','support.article']::regclass[]
        LOOP
            EXECUTE format('DELETE FROM %s WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)',fixture_table);
        END LOOP;
    END IF;
END
$support$;
DO $workbench$
BEGIN
    IF to_regclass('workbench.query_history') IS NOT NULL THEN
        DELETE FROM workbench.query_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM workbench.saved_query WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM workbench.validation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM workbench.scope_lease WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$workbench$;
DO $copilot$
DECLARE
    fixture_table regclass;
BEGIN
    IF to_regclass('ai.conversation') IS NOT NULL THEN
        FOREACH fixture_table IN ARRAY ARRAY['knowledge.retrieval_history','ai.response_evidence','ai.action_proposal',
            'ai.feedback','ai.tool_execution','ai.usage_record','ai.message','ai.request_context','ai.conversation',
            'ai.model_configuration','knowledge.embedding_metadata','knowledge.chunk','knowledge.document_version',
            'knowledge.document']::regclass[]
        LOOP
            EXECUTE format('DELETE FROM %s WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant)', fixture_table);
        END LOOP;
    END IF;
END
$copilot$;
DO $operations$
BEGIN
    IF to_regclass('integration.message') IS NOT NULL THEN
        DELETE FROM monitoring.alert_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM monitoring.alert WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM monitoring.health_result WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM monitoring.health_check WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM monitoring.operational_log WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        IF to_regclass('monitoring.operational_log_archive') IS NOT NULL THEN DELETE FROM monitoring.operational_log_archive WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant); END IF;
        DELETE FROM scheduler.job_attempt WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.job_execution WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.job_schedule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.job_dependency WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.maintenance_window WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.job_definition WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.execution_host WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM scheduler.job_group WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.replay_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM event.delivery_checkpoint WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM event.delivery_acknowledgement WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM event.delivery_attempt WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM event.outbox_delivery WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM event.delivery_subscription WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.message_detail WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.message_attempt WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.message_payload WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.message WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.interface_definition WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.transformation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.endpoint WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM integration.external_system WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$operations$;
DELETE FROM event.operation_key WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM event.outbox_event WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DO $shipping$
BEGIN
    IF to_regclass('shipping.shipment') IS NOT NULL THEN
        DELETE FROM transport.dispatch WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM transport.document WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.confirmation_failure WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.confirmation_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.reopening WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.closure WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.trailer_seal WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.verification_finding WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.verification WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.scan WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.assignment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.load_shipment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM loading.load_header WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.tracking_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.shipment_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.shipment_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.shipment_carton WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.shipment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM shipping.policy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.visit_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.gate_transaction WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inbound.dock_appointment WHERE direction='OUTBOUND' AND tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.trailer_visit WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.gate WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM yard.trailer WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$shipping$;
DO $execution$
BEGIN
    IF to_regclass('packing.staging_confirmation') IS NOT NULL THEN
        DELETE FROM packing.staging_confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.staging_assignment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('packing.carton') IS NOT NULL THEN
        DELETE FROM packing.label_generation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.label_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.carton_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.reversal WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.carton_content WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.carton WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.cartonization_candidate WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.cartonization_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.cartonization_plan WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.carton_type WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.item_rule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM packing.station_session WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('picking.short_pick') IS NOT NULL THEN
        DELETE FROM picking.short_pick_resolution WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM picking.short_pick WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('picking.confirmation') IS NOT NULL THEN
        IF to_regclass('picking.reversal') IS NOT NULL THEN
            DELETE FROM picking.reversal WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        END IF;
        DELETE FROM picking.confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM picking.container WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM task.execution_location WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('replenishment.request') IS NOT NULL THEN
        DELETE FROM replenishment.confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM replenishment.request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('task.work_group') IS NOT NULL THEN
        DELETE FROM task.work_group_member WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM task.work_group WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM task.execution_dependency WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM task.execution_exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$execution$;
DO $wave$
BEGIN
    IF to_regclass('wave.wave_header') IS NOT NULL THEN
        UPDATE wave.wave_header SET active_plan_id=NULL WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        IF to_regclass('wave.release_backorder') IS NOT NULL THEN
            DELETE FROM wave.release_backorder WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        END IF;
        DELETE FROM wave.release_attempt WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.pick_detail WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.allocation_result WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.order_commitment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_release WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.replenishment_requirement WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.shortage WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.allocation_candidate WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.allocation_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.plan_detail WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_plan WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_demand WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_order WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_header WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_selection_rule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.wave_template WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.allocation_rule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.allocation_strategy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.release_policy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM wave.pick_location WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('outbound.outbound_order') IS NOT NULL THEN
        DELETE FROM outbound.order_import_error WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_import_record WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_import_batch WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_eligibility_result WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_release_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_cancellation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_backorder WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_split WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_hold WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_status_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_route WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_address WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.order_fulfillment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.outbound_order_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM outbound.outbound_order WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM config.outbound_policy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM master.route_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM master.customer_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM master.carrier_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM master.address_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('inventory.demand_reference') IS NOT NULL THEN
        DELETE FROM inventory.reservation_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.reservation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.demand_reference WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$wave$;
DO $inventory$
BEGIN
    IF to_regclass('inventory.hold_history') IS NOT NULL THEN
        DELETE FROM inventory.hold_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('inventory.count_plan') IS NOT NULL THEN
        DELETE FROM inventory.count_variance WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.count_result WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.count_task WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.count_location WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.physical_session WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.count_plan WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('inventory.movement_request') IS NOT NULL THEN
        DELETE FROM inventory.movement_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.movement_serial WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.movement_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.movement_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
    IF to_regclass('inventory.stock_snapshot') IS NOT NULL THEN
        DELETE FROM inventory.reconciliation_evidence WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.reconciliation_detail WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.external_snapshot_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.reconciliation_session WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.snapshot_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
        DELETE FROM inventory.stock_snapshot WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
    END IF;
END
$inventory$;
DELETE FROM putaway.putaway_confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_candidate WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_assignment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM task.task_status_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM task.work_task WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_rule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM putaway.putaway_strategy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM quality.inspection_result WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM quality.inspection_request WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt_exception WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt_status_history WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt_confirmation WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt_lpn WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.receipt WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.inbound_shipment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.dock_appointment WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.asn_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.asn_carton WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.asn_pallet WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.asn WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.purchase_order_schedule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.purchase_order_line WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inbound.purchase_order WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_transaction WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_hold WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_serial WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_balance WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.lpn_detail WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_lot WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM inventory.inventory_lpn WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM config.receiving_policy WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM config.location_profile WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM config.operating_warehouse WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_storage_rule WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_warehouse WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_barcode WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_packaging WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_uom WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_dimension WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.item_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM master.supplier_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
CREATE TEMP TABLE inbound_browser_warehouse ON COMMIT DROP AS
SELECT w.id FROM facility.warehouse_master w JOIN tenant.company_master c ON c.id = w.company_id
WHERE c.tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM facility.location_master WHERE warehouse_id IN (SELECT id FROM inbound_browser_warehouse);
DELETE FROM facility.warehouse_zone WHERE warehouse_id IN (SELECT id FROM inbound_browser_warehouse);
DELETE FROM facility.warehouse_master WHERE id IN (SELECT id FROM inbound_browser_warehouse);
DELETE FROM tenant.company_master WHERE tenant_id IN (SELECT id FROM inbound_browser_tenant);
DELETE FROM tenant.tenant_master WHERE id IN (SELECT id FROM inbound_browser_tenant);
COMMIT;
'@ | & (Join-Path $PostgresBin 'psql.exe') -X -w -q -h 127.0.0.1 -p $port -U warehouse_app -d warehouse_os_test -v ON_ERROR_STOP=1 -v "demo_code=$DemoTenantCode"
    if ($LASTEXITCODE -ne 0) { throw 'Inbound browser fixture cleanup failed.' }
    if ($DemoTenantCode) { Write-Output "Removed any matching demo fixture $DemoTenantCode from warehouse_os_test." }
    else { Write-Output 'Inbound browser fixtures removed from warehouse_os_test.' }
} finally {
    $env:PGPASSWORD = $previous
}
