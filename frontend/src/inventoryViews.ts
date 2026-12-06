import type { Action, Field, View } from './inboundViews'

const read = 'inventory.read'
const adjust = 'inventory.adjust'
const approve = 'inventory.approve'
const move = 'inventory.move'
const hold = 'inventory.hold'
const release = 'inventory.release'
const reserve = 'inventory.reserve'
const count = 'inventory.count'
const reconcile = 'inventory.reconcile'
const policy = 'inventory.policy'

const field = (name: string, label: string, type?: Field['type'], optional = false): Field => ({ name, label, type, optional })
const lookup = (name: string, label: string, reference: string, optional = false): Field => ({ name, label, reference, optional })
const choice = (name: string, label: string, ...choices: string[]): Field => ({ name, label, choices, initial: choices[0] })
const location = (name: string, label: string, optional = false): Field =>
  ({ ...lookup(name, label, 'stock-locations', optional), referenceId: 'location_id' })
const storage = (name: string, label: string): Field =>
  ({ ...lookup(name, label, 'storage'), referenceId: 'location_id' })
const create = (label: string, permission: string, route: string, fields: Field[], idempotent = false): Action =>
  ({ label, permission, route, fields, idempotent, match: false })
const command = (label: string, permission: string, route: string, states: string[], fields?: Field[]): Action =>
  ({ label, permission, route, states, fields })
const view = (path: string, title: string, columns: string[], permission = read, primary = true): View =>
  ({ path, title, columns, permission, primary, detail: true })
const related = (path: string, title: string, columns: string[], permission = read): View =>
  view(path, title, columns, permission, false)

const balance = lookup('balanceId', 'Inventory position', 'details')
const lpn = lookup('lpnId', 'License plate', 'lpns', true)
const item = lookup('itemId', 'Item', 'items')
const quantity = field('quantity', 'Base quantity', 'quantity')
const serials = field('serials', 'Serial numbers', 'codes', true)
const reason = (type: 'ADJUSTMENT' | 'HOLD'): Field =>
  ({ ...lookup('reasonCodeId', 'Reason code', 'reason-codes'), referenceStatus: type })
const reasonNote = field('justification', 'Business justification', 'textArea')
const notes = field('notes', 'Notes', 'textArea')
const countStatus = ['SCHEDULED', 'OPEN', 'COMPLETED', 'CANCELLED']
const planColumns = ['code', 'scheduled_at', 'opened_at', 'closed_at', 'status']
const countPlan = (kind: 'CYCLE' | 'PHYSICAL', label: string) => create(label, count, 'count-plans', [
  field('code', 'Plan code'),
  { name: 'kind', label: 'Plan type', initial: kind, hidden: true },
  field('scheduledAt', 'Scheduled for', 'time', true),
  { name: 'locationIds', label: 'Count location', type: 'lines', flatten: 'location',
    children: [{ ...location('location', 'Location'), reference: 'count-locations' }] },
  ...(kind === 'CYCLE' ? [{ ...item, optional: true, reference: 'count-items' }] : []),
])
const planActions = [
  command('Open count', count, 'count-plans/{id}/open', ['SCHEDULED']),
  command('Complete count', count, 'count-plans/{id}/complete', ['OPEN']),
  command('Cancel count', count, 'count-plans/{id}/cancel', ['SCHEDULED', 'OPEN']),
]
const stockColumns = ['item_code', 'base_uom', 'location_code', 'lpn_code', 'lot_code', 'quantity', 'allocatable_quantity',
  'reserved_quantity', 'held_quantity', 'status']

export const policyFields = [
  field('adjustmentThreshold', 'Approval threshold (base quantity)', 'quantity'),
  field('restrictExpired', 'Block expired allocations', 'flag'),
  field('nearExpiryDays', 'Near-expiry days', 'quantity'),
  field('ageYoungDays', 'Recent stock cutoff (days)', 'quantity'),
  field('ageOldDays', 'Old stock cutoff (days)', 'quantity'),
  field('reconciliationWindowMinutes', 'Reconciliation timing window (minutes)', 'quantity'),
]

export const inventoryViews: View[] = [
  { ...view('summary', 'Inventory Summary', ['item_code', 'base_uom', 'on_hand', 'available', 'reserved', 'held', 'staged']),
    related: ['availability', 'diagnostics', 'policy-revisions'] },
  { ...view('details', 'Inventory Details', stockColumns), filters: ['AVAILABLE', 'QUARANTINE', 'BLOCKED'] },
  view('locations', 'Location Inventory', ['location_code', 'item_code', 'base_uom', 'on_hand', 'available', 'reserved', 'held']),
  { ...view('lpns', 'LPN Management', ['code', 'kind', 'locations', 'created_at']), related: ['details', 'movements'] },
  { ...view('lots', 'Lot and Serial Inventory', ['code', 'item_code', 'expiration_date', 'on_hand']), related: ['serials', 'expiry-alerts'] },
  { ...view('adjustments', 'Inventory Adjustments', ['id', 'status', 'reason_code_id', 'justification', 'actor_id', 'approver_id']),
    filters: ['PENDING', 'APPROVED', 'EXECUTED', 'REJECTED'], related: ['adjustment-lines'],
    create: create('Request adjustment', adjust, 'adjustments', [reason('ADJUSTMENT'), reasonNote,
      { name: 'lines', label: 'Adjustment line', type: 'lines', children: [balance, field('delta', 'Signed base quantity', 'quantity'), serials] }], true),
    actions: [
      { ...command('Approve adjustment', approve, 'adjustments/{id}/approve', ['PENDING']), excludeActorField: 'actor_id' },
      { ...command('Reject adjustment', approve, 'adjustments/{id}/reject', ['PENDING']), excludeActorField: 'actor_id' },
      { ...command('Execute adjustment', adjust, 'adjustments/{id}/execute', ['APPROVED']), idempotent: true },
    ] },
  { ...view('movements', 'Inventory Movements', ['id', 'lpn_code', 'source_code', 'destination_code', 'split_lpn_code', 'status']),
    filters: ['PLANNED', 'IN_PROGRESS', 'CONFIRMED', 'CANCELLED', 'EXCEPTION'], related: ['movement-lines', 'movement-history', 'transfers'],
    create: create('Plan movement', move, 'movements', [{ ...balance, label: 'Position for a partial move', optional: true },
      { ...lpn, label: 'License plate for a whole move' }, storage('destinationLocationId', 'Destination'),
      { ...quantity, label: 'Split quantity', optional: true }, field('splitLpnCode', 'New license plate for split stock', undefined, true), serials], true),
    actions: [
      command('Start movement', move, 'movements/{id}/start', ['PLANNED']),
      { ...command('RF confirm movement', move, 'movements/{id}/confirm', ['IN_PROGRESS'],
        [field('lpn', 'Scan license plate', 'scanner'), field('destination', 'Scan destination', 'scanner')]), ownerField: 'assigned_actor_id' },
      command('Record movement exception', move, 'movements/{id}/exception', ['PLANNED', 'IN_PROGRESS'], [notes]),
      command('Cancel movement', move, 'movements/{id}/cancel', ['PLANNED', 'IN_PROGRESS']),
    ] },
  { ...view('holds', 'Inventory Holds', ['id', 'item_code', 'lpn_code', 'lot_code', 'location_code', 'held_quantity', 'reason', 'status']),
    filters: ['ACTIVE', 'RELEASED'], related: ['hold-history'],
    create: create('Place hold', hold, 'holds', [{ ...balance, optional: true }, { ...item, optional: true },
      location('locationId', 'Location', true), lpn, lookup('lotId', 'Lot', 'lots', true),
      { ...quantity, label: 'Quantity to hold on selected position', optional: true }, reason('HOLD'), reasonNote], true),
    actions: [{ ...command('Release hold', release, 'holds/{id}/release', ['ACTIVE']), requires: { reason: 'MANUAL' } }] },
  { ...view('reservations', 'Inventory Reservations', ['id', 'business_reference', 'balance_id', 'reserved_quantity', 'remaining_quantity', 'expires_at', 'effective_status']),
    filters: ['ACTIVE', 'STALE', 'CONSUMED', 'CANCELLED', 'RELEASED', 'EXPIRED'],
    related: ['demands', 'reservation-history', 'availability'],
    create: create('Reserve inventory', reserve, 'reservations', [lookup('demandId', 'Demand reference', 'demands'),
      lookup('balanceId', 'Eligible inventory position', 'availability'), quantity,
      field('expiresAt', 'Expires at', 'time'), field('allowPartial', 'Allow partial reservation', 'flag')], true),
    actions: [
      { ...command('Consume reservation', reserve, 'reservations/{id}/consume', ['ACTIVE'], [quantity, serials]), idempotent: true },
      command('Release reservation', reserve, 'reservations/{id}/release', ['ACTIVE']),
      command('Cancel reservation', reserve, 'reservations/{id}/cancel', ['ACTIVE']),
      command('Expire reservation', reserve, 'reservations/{id}/expire', ['ACTIVE']),
    ] },
  { ...view('cycle-plans', 'Cycle Count Planner', planColumns, count), filters: countStatus,
    create: countPlan('CYCLE', 'Schedule cycle count'), actions: planActions, related: ['count-tasks', 'count-variances'] },
  { ...view('count-tasks', 'Cycle Count Tasks', ['id', 'plan_code', 'location_code', 'lpn_code', 'item_code', 'attempt', 'status'], count),
    filters: ['OPEN', 'COUNTING', 'COUNTED', 'VARIANCE', 'APPROVED', 'CANCELLED'], related: ['count-results', 'count-variances'],
    actions: [
      command('Assign to me', count, 'count-tasks/{id}/start', ['OPEN']),
      { ...command('RF submit count', count, 'count-tasks/{id}/submit', ['COUNTING'],
        [field('location', 'Scan count location', 'scanner'), field('lpn', 'Scan counted license plate', 'scanner', true), quantity]),
        idempotent: true, ownerField: 'counter_id' },
    ] },
  { ...view('physical-sessions', 'Physical Inventory', planColumns, count), filters: countStatus,
    create: countPlan('PHYSICAL', 'Schedule physical inventory'), actions: planActions, related: ['count-tasks'] },
  { ...view('reconciliations', 'Inventory Reconciliation', ['control_reference', 'source_system', 'snapshot_id', 'observed_at', 'status'], reconcile),
    filters: ['MATCHED', 'REVIEW', 'RESOLVED'], related: ['snapshots', 'reconciliation-details', 'reconciliation-evidence', 'external-lines'],
    create: { ...create('Import external CSV', reconcile, 'reconciliations/csv', [
      lookup('localSnapshotId', 'WarehouseOS snapshot', 'snapshots'), field('source', 'Source system'),
      field('controlReference', 'External control reference'), field('observedAt', 'External snapshot time', 'time'),
      { ...field('csv', 'CSV content', 'textArea'), placeholder: 'item,uom,quantity' },
    ], true), csvField: 'csv' },
    actions: [command('Resolve reconciliation', reconcile, 'reconciliations/{id}/resolve', ['REVIEW'], [field('note', 'Review notes', 'textArea')])] },
  { ...view('aging', 'Inventory Aging', ['item_code', 'lpn_code', 'location_code', 'base_uom', 'quantity', 'received_at', 'age_days', 'age_bucket']),
    filters: ['RECENT', 'AGING', 'OLD'], related: ['policy-revisions'] },
  { ...view('expiry-alerts', 'Expiry Alerts', ['item_code', 'lot_code', 'lpn_code', 'quantity', 'base_uom', 'expiration_date', 'expiry_status']),
    filters: ['NEAR_EXPIRY', 'EXPIRED'], related: ['policy-revisions'] },
  { ...view('transactions', 'Transaction History', ['id', 'action', 'item_code', 'lpn_code', 'stock_delta', 'prior_quantity', 'after_quantity', 'created_at']),
    filters: ['RECEIVE', 'MOVE', 'RESTATUS', 'ADJUST', 'CONSUME', 'SPLIT_OUT', 'SPLIT_IN'] },
  view('diagnostics', 'Inventory Diagnostics', ['kind', 'entity_type', 'reference', 'detail', 'reason_code_id', 'observed_at', 'correlation_id'], read, false),
  related('availability', 'Available to Allocate', stockColumns),
  related('serials', 'Serial Inventory', ['code', 'item_code', 'lpn_code', 'location_code', 'status']),
  related('adjustment-lines', 'Adjustment Lines', ['adjustment_id', 'balance_id', 'item_id', 'requested_delta', 'prior_quantity', 'after_quantity']),
  related('hold-history', 'Hold History', ['hold_id', 'action', 'quantity', 'created_at', 'correlation_id']),
  related('movement-lines', 'Movement Lines', ['movement_id', 'balance_id', 'destination_location_id', 'quantity', 'active']),
  related('movement-history', 'Movement History', ['movement_id', 'status', 'actor_id', 'created_at', 'correlation_id']),
  { ...related('transfers', 'Transfer Requests', ['external_reference', 'destination_warehouse_id', 'item_id', 'quantity', 'status']),
    create: create('Draft cross-warehouse transfer', move, 'transfers',
      [field('destinationWarehouseId', 'Destination warehouse ID'), item, quantity, field('externalReference', 'Business reference')], true) },
  related('reservation-history', 'Reservation History', ['reservation_id', 'action', 'quantity', 'created_at', 'correlation_id']),
  { ...related('demands', 'Demand References', ['business_reference', 'item_id', 'source', 'requested_quantity']),
    create: create('Register demand', reserve, 'demands', [item, choice('source', 'Demand source', 'INTERNAL', 'EXTERNAL', 'FULFILLMENT'),
      field('reference', 'Business reference'), quantity]) },
  related('count-results', 'Count History', ['task_id', 'attempt', 'counted_quantity', 'actor_id', 'created_at', 'correlation_id'], count),
  { ...related('count-variances', 'Count Variances', ['id', 'task_id', 'expected_quantity', 'counted_quantity', 'delta', 'status'], approve),
    filters: ['OPEN', 'RECOUNT', 'APPROVED', 'CANCELLED'],
    actions: [
      { ...command('Request recount', approve, 'count-variances/{id}/recount', ['OPEN']), excludeActorField: 'counter_id' },
      { ...command('Approve variance', approve, 'count-variances/{id}/approve', ['OPEN'], [reason('ADJUSTMENT'), notes, serials]),
        excludeActorField: 'counter_id' },
    ] },
  { ...related('snapshots', 'WarehouseOS Snapshots', ['control_reference', 'captured_at', 'ledger_watermark'], reconcile),
    related: ['snapshot-lines'], create: create('Capture local snapshot', reconcile, 'snapshots', [field('controlReference', 'Local control reference')], true) },
  related('snapshot-lines', 'Snapshot Balances', ['item_code', 'base_uom', 'quantity', 'snapshot_id'], reconcile),
  related('external-lines', 'Imported Rows', ['row_number', 'item_reference', 'uom', 'reported_quantity', 'base_quantity', 'mapping_status'], reconcile),
  related('reconciliation-details', 'Reconciliation Findings',
    ['kind', 'item_id', 'wms_quantity', 'external_quantity', 'expected_external_quantity', 'observed_delta', 'description'], reconcile),
  related('reconciliation-evidence', 'Reconciliation Evidence', ['item_id', 'transaction_id', 'receipt_id', 'stock_delta', 'occurred_at', 'correlation_id'], reconcile),
  { ...related('policy-revisions', 'Inventory Policy', ['revision', 'adjustment_threshold', 'restrict_expired', 'near_expiry_days', 'age_young_days', 'age_old_days']),
    create: { label: 'Save inventory policy', route: 'policy', permission: policy, method: 'PUT', match: 'revision', fields: policyFields } },
]
