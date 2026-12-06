import type { Action, Field, View } from './inboundViews'

const read = 'outbound.read'
const create = 'outbound.create'
const modify = 'outbound.modify'
const imports = 'outbound.import'
const hold = 'outbound.hold'
const cancel = 'outbound.cancel'
const split = 'outbound.split'
const backorder = 'outbound.backorder'
const diagnostics = 'outbound.diagnostics'
const policy = 'outbound.policy'

const field = (name: string, label: string, type?: Field['type'], optional = false): Field => ({ name, label, type, optional })
const quantity = (name: string, label: string, optional = false) => field(name, label, 'quantity', optional)
const choice = (name: string, label: string, ...choices: string[]): Field => ({ name, label, choices, initial: choices[0] })
const lookup = (name: string, label: string, reference: string, optional = true): Field =>
  ({ name, label, reference, referenceId: 'code', optional })
const reason = (type: 'CANCELLATION' | 'OTHER' | 'HOLD'): Field => ({
  name: 'reasonCodeId', label: 'Reason code', reference: 'reason-codes', referenceStatus: type,
})
const line = (optional = false): Field => ({
  name: 'lineId', label: 'Order line', reference: 'lines', referenceScoped: true, optional,
})
const notes = field('notes', 'Notes', 'textArea')
const open = ['DRAFT', 'OPEN']
const states = [...open, 'CANCELLED', 'SPLIT']
const view = (path: string, title: string, columns: string[], permission = read, primary = true): View =>
  ({ path, title, columns, permission, primary, detail: true })
const action = (label: string, permission: string, route: string, states: string[], fields?: Field[]): Action =>
  ({ label, permission, route, states, fields })

const headerFields: Field[] = [
  { ...lookup('type', 'Order type', 'types', false), rowKey: 'order_type' },
  lookup('priority', 'Priority', 'priorities', false),
  lookup('serviceLevel', 'Service level', 'service-levels', false),
  lookup('customer', 'Customer', 'customers'),
  lookup('store', 'Store', 'stores'),
  lookup('supplier', 'Supplier', 'suppliers'),
  field('destinationWarehouseId', 'Destination warehouse ID for transfer demand', undefined, true),
  { ...lookup('destination', 'Destination address', 'destinations'), rowKey: 'destination_code' },
  { ...lookup('route', 'Route', 'routes'), rowKey: 'route_code' },
  field('eventCode', 'Seasonal event code', undefined, true),
  field('requestedShipDate', 'Requested ship date', 'date'),
  field('lateShipDate', 'Late ship date', 'date'),
  field('deliveryDate', 'Delivery date', 'date', true),
  field('deliveryInstructions', 'Delivery instructions', 'textArea', true),
]

const intake: Action = {
  label: 'Create order', permission: create, route: 'orders', match: false, idempotent: true,
  group: { name: 'header', fields: headerFields.map(field => field.name) },
  fields: [field('code', 'Order code'), ...headerFields, {
    name: 'lines', label: 'Order line', type: 'lines',
    children: [
      field('lineReference', 'Line reference'), lookup('item', 'Item', 'items', false), field('uom', 'Requested UOM'),
      quantity('quantity', 'Requested quantity'), field('lot', 'Required lot code', undefined, true),
      quantity('minShelfLifeDays', 'Minimum shelf life in days', true),
    ],
  }],
}
const orderActions = [
  { ...action('Amend order', modify, 'orders/{id}', open, headerFields), method: 'PUT' as const },
  action('Validate order', modify, 'orders/{id}/validate', ['DRAFT']),
  action('Place order hold', hold, 'orders/{id}/hold', open, [reason('HOLD'), notes]),
  { ...action('Cancel demand', cancel, 'orders/{id}/cancel', open, [reason('CANCELLATION'), notes,
    line(true), quantity('quantity', 'Base quantity to cancel', true)]), idempotent: true },
  { ...action('Split demand', split, 'orders/{id}/split', open, [field('childCode', 'Child order code'), reason('OTHER'), notes,
    { name: 'lines', label: 'Split line', type: 'lines', children: [line(), quantity('quantity', 'Base quantity to split')] }]), idempotent: true },
  action('Defer to backorder', backorder, 'orders/{id}/backorder', ['OPEN'],
    [line(), quantity('quantity', 'Deferred base quantity'), field('reviewDate', 'Review date', 'date'), reason('OTHER'), notes]),
  action('Record order exception', modify, 'orders/{id}/exceptions', open,
    [choice('severity', 'Severity', 'BLOCK', 'WARNING'), notes]),
]
const columns = ['code', 'order_type', 'destination_code', 'priority', 'requested_ship_date', 'status', 'eligibility']
const historyColumns = ['control_reference', 'source_system', 'format', 'imported_count', 'failed_count', 'duplicate_count', 'status', 'created_at']
const relatedOrder = ['lines', 'address-snapshots', 'route-snapshots', 'holds', 'exceptions', 'backorders',
  'history', 'splits', 'cancellations', 'eligibility-history']
const importFields = [choice('source', 'Source system', 'RMS', 'OMS', 'ERP'), field('controlReference', 'Batch control reference')]
const csvColumns = 'external_reference,order_type,priority,service_level,customer,store,supplier,destination_warehouse_id,destination,route,event_code,requested_ship_date,late_ship_date,delivery_date,delivery_instructions,line_reference,item,uom,quantity,lot,min_shelf_life_days'

export const policyFields = [
  field('timeZone', 'Warehouse time zone'), quantity('planningDays', 'Planning days'),
  field('requireRoute', 'Require route', 'flag'), quantity('maxPriorityRank', 'Lowest eligible priority rank'),
  choice('lateShipAction', 'Late ship date handling', 'BLOCK', 'WARN'), field('allowPartial', 'Allow partial fulfillment', 'flag'),
  choice('shortageAction', 'Shortage handling', 'BLOCK', 'PARTIAL', 'BACKORDER'), field('allowSplit', 'Allow demand splitting', 'flag'),
  quantity('cancellationDaysBeforeShip', 'Cancellation cutoff days', true), field('allowBackorder', 'Allow backorders', 'flag'),
  quantity('ageWarningDays', 'Aged open order threshold'), field('eventCodes', 'Enabled event codes', 'codes', true),
]

export const outboundViews: View[] = [
  { ...view('dashboard', 'Outbound Dashboard', ['status', 'order_count', 'eligible_count', 'aged_count']),
    related: ['planner', 'aged-orders', 'diagnostics', 'policy-revisions'], detail: false },
  view('planner', 'Outbound Planner', [], read),
  { ...view('orders', 'Order Management', columns), filters: states, create: intake, actions: orderActions, related: ['order-details'] },
  { ...view('order-details', 'Order Details', columns), parent: 'orders', filters: states, actions: orderActions, related: relatedOrder },
  { ...view('lines', 'Order Lines', ['order_code', 'line_reference', 'item_code', 'requested_quantity', 'requested_uom', 'ordered_quantity',
    'remaining_quantity', 'backordered_quantity', 'planned_quantity', 'allocated_quantity', 'picked_quantity', 'packed_quantity',
    'shipped_quantity', 'cancelled_quantity', 'base_uom', 'status']), filters: ['DRAFT', 'OPEN', 'BACKORDERED', 'CANCELLED', 'SPLIT'] },
  { ...view('import', 'Order Import', historyColumns, imports), parent: 'import-batches',
    related: ['import-batches', 'import-records', 'import-errors'], creates: [
      { label: 'Import JSON orders', permission: imports, route: 'imports/{id}/json', routeField: 'source', match: false,
        idempotent: true, fields: [...importFields, field('orders', 'JSON order array', 'json')] },
      { label: 'Import CSV orders', permission: imports, route: 'imports/{id}/csv', routeField: 'source', csvField: 'csv', match: false,
        idempotent: true, fields: [...importFields, { ...field('csv', 'CSV order rows', 'textArea'), placeholder: csvColumns }] },
    ] },
  { ...view('import-batches', 'Import History', historyColumns, imports), filters: ['PROCESSING', 'COMPLETED', 'COMPLETED_WITH_ERRORS'],
    related: ['import-records', 'import-errors'] },
  { ...view('holds', 'Order Holds', ['order_code', 'reason_code', 'notes', 'created_at', 'status']),
    filters: ['ACTIVE', 'RELEASED'],
    actions: [action('Release order hold', hold, 'holds/{id}/release', ['ACTIVE'], [notes])] },
  { ...view('exceptions', 'Order Exceptions', ['order_code', 'diagnostic_code', 'severity', 'detail', 'status']),
    filters: ['OPEN', 'RESOLVED'],
    actions: [action('Resolve order exception', modify, 'exceptions/{id}/resolve', ['OPEN'], [notes])] },
  { ...view('backorders', 'Backorders', ['order_code', 'item_code', 'base_uom', 'quantity', 'review_date', 'status']),
    filters: ['OPEN', 'REOPENED', 'CANCELLED'],
    actions: [action('Reopen demand', backorder, 'backorders/{id}/reopen', ['OPEN'], [notes])] },
  view('aged-orders', 'Aged Open Orders', ['code', 'destination_code', 'requested_ship_date', 'late_ship_date', 'age_days', 'eligibility']),
  view('history', 'Order Status History', ['order_code', 'line_id', 'previous_status', 'status', 'action', 'notes', 'actor_id', 'created_at', 'correlation_id']),
  { ...view('import-records', 'Import Records', ['batch_id', 'row_number', 'external_reference', 'order_id', 'attempt', 'status'], imports, false),
    filters: ['PENDING', 'IMPORTED', 'FAILED', 'DUPLICATE'],
    actions: [action('Retry failed record', imports, 'import-records/{id}/retry', ['FAILED'])] },
  view('import-errors', 'Import Errors', ['batch_id', 'record_id', 'attempt', 'diagnostic_code', 'detail', 'correlation_id'], imports, false),
  view('address-snapshots', 'Address Snapshots', ['order_id', 'order_version', 'destination_code', 'city', 'country_code'], read, false),
  view('route-snapshots', 'Route Snapshots', ['order_id', 'order_version', 'route_code', 'master_version'], read, false),
  view('splits', 'Demand Splits', ['order_id', 'line_id', 'child_order_id', 'child_line_id', 'quantity', 'reason_code_id'], read, false),
  view('cancellations', 'Cancelled Quantities', ['order_id', 'line_id', 'quantity', 'reason_code_id', 'notes'], read, false),
  view('eligibility-history', 'Eligibility History', ['order_code', 'eligible', 'policy_revision', 'planning_date', 'created_at'], read, false),
  { ...view('diagnostics','Outbound Diagnostics',['diagnostic_code','order_code','detail','policy_revision','observed_at','correlation_id'],diagnostics,false),
    filters: ['ORDER_MISSING_FROM_PLANNER','INVALID_ITEM_CONFIGURATION','INVALID_UOM_CONVERSION','MISSING_ROUTE',
      'ACTIVE_ORDER_HOLD','AGED_OPEN_ORDER','FAILED_IMPORT','DUPLICATE_EXTERNAL_ORDER','OUTSIDE_PLANNING_WINDOW',
      'INCONSISTENT_FULFILLMENT','MISSING_OUTBOX_EVENT'] },
  { ...view('policy-revisions', 'Outbound Policy', ['revision', 'time_zone', 'planning_days', 'require_route',
    'shortage_action', 'allow_partial', 'age_warning_days'], read, false),
    create: { label: 'Save outbound policy', permission: policy, route: 'policy', method: 'PUT', match: 'revision', fields: policyFields } },
]
