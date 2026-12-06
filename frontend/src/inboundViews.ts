export type Row = Record<string, string | number | boolean | null>
export type Field = {
  name: string; label: string; type?: 'quantity' | 'date' | 'time' | 'flag' | 'scanner' | 'lines' | 'codes' | 'textArea' | 'json'
  optional?: boolean; choices?: string[]; children?: Field[]; initial?: string | boolean
  reference?: string; referenceId?: string; referenceKind?: string; referenceStatus?: string
  hidden?: boolean; flatten?: string; placeholder?: string; rowKey?: string; referenceScoped?: boolean
  referenceQuery?: Record<string, string>
}
export type Action = {
  label: string; permission: string; route: string; method?: 'PUT' | 'DELETE'; match?: string | false
  idempotent?: boolean; fields?: Field[]; states?: string[]; routeField?: string; csvField?: string
  ownerField?: string; excludeActorField?: string; requires?: Record<string, string | boolean>
  additionalPermission?: string
  group?: { name: string; fields: string[] }
}
export type View = {
  path: string; title: string; permission: string; columns: string[]; filters?: string[]
  create?: Action; actions?: Action[]; related?: string[]; primary?: boolean
  parent?: string; detail?: boolean
  creates?: Action[]
  query?: Record<string, string>
  requestFilters?: Field[]
  navigationId?: string
}

const inbound = 'inbound.read'
const manage = 'inbound.write'
const receiving = 'receiving.execute'
const putaway = 'putaway.execute'
const policy = 'inbound.policy.write'
const open = ['OPEN', 'PARTIAL']
const completed = ['OPEN', 'PARTIAL', 'RECEIVED', 'CANCELLED']
const required = (name: string, label: string, type?: Field['type']): Field => ({ name, label, type })
const optional = (name: string, label: string, type?: Field['type']): Field => ({ name, label, type, optional: true })
const select = (name: string, label: string, ...choices: string[]): Field => ({ name, label, choices, initial: choices[0] })
const lookup = (name: string, label: string, reference: string, optional = false): Field => ({ name, label, reference, optional })
const location = (name: string, label: string, kind: string): Field =>
  ({ ...lookup(name, label, 'location-profiles'), referenceId: 'location_id', referenceKind: kind })
const lines = (name: string, label: string, children: Field[], optional = false): Field =>
  ({ name, label, type: 'lines', children, optional })
const flag = (name: string, label: string): Field => required(name, label, 'flag')
const code = required('code', 'Code')
const delivery = required('expectedDate', 'Expected delivery date', 'date')
const quantity = required('quantity', 'Quantity', 'quantity')
const supplier = lookup('supplierId', 'Supplier', 'suppliers')
const uom = required('uom', 'Unit of measure')
const po = lookup('poId', 'Purchase order', 'expected-receipts')
const asn = lookup('asnId', 'ASN', 'asns', true)
const poLine = lookup('poLineId', 'Purchase order line', 'purchase-order-lines')
const balance = lookup('balanceId', 'Inventory balance', 'inventory-balances')
const trailer = required('trailerReference', 'Trailer reference')

export const putawayStrategyFields = [code, select('ordering', 'Ordering', 'PRIORITY', 'CONSOLIDATE'),
  lines('rules', 'Zone rule', [lookup('zoneId', 'Zone', 'zones'), required('priority', 'Priority', 'quantity')], true)]

const create = (label: string, permission: string, route: string, fields: Field[]): Action =>
  ({ label, permission, route, fields, match: false })
const action = (label: string, permission: string, route: string, states: string[], fields?: Field[]): Action =>
  ({ label, permission, route, states, fields })

const all: View[] = [
  { path: 'diagnostics', title: 'Inbound Planner', permission: inbound, primary: true,
    columns: ['kind', 'reference', 'detail', 'observed_at'],
    filters: ['MISSING_ASN_RECEIPT', 'RECEIVING_QUANTITY_DISCREPANCY', 'STUCK_RECEIVING', 'MISSING_PUTAWAY_TASK',
      'NO_ELIGIBLE_LOCATION', 'QUARANTINED_INVENTORY', 'MISSING_RECEIPT_CONFIRMATION'] },
  { path: 'purchase-orders', title: 'Purchase Orders', permission: inbound, primary: true,
    columns: ['code', 'supplier_id', 'expected_date', 'status'], filters: completed,
    create: create('Create purchase order', manage, 'purchase-orders', [
      code, optional('externalId', 'External ID'), supplier, delivery, optional('tolerancePercent', 'Tolerance percent', 'quantity'),
      lines('lines', 'Order line', [lookup('itemId', 'Item', 'items'), uom, quantity,
        lines('schedules', 'Delivery schedule', [required('date', 'Delivery date', 'date'), quantity], true)]),
    ]),
    actions: [
      { ...action('Edit purchase order', manage, 'purchase-orders/{id}', ['OPEN'],
        [delivery, optional('tolerancePercent', 'Tolerance percent', 'quantity'),
          lines('lines', 'Quantity change', [lookup('lineId', 'Purchase order line', 'purchase-order-lines'), quantity], true)]),
      method: 'PUT' },
      action('Cancel purchase order', manage, 'purchase-orders/{id}/cancel', ['OPEN']),
    ], related: ['purchase-order-lines', 'delivery-schedules'] },
  { path: 'expected-receipts', title: 'Expected Receipts', permission: inbound, primary: true,
    columns: ['code', 'supplier_id', 'expected_date', 'status'], filters: open, related: ['asns'] },
  { path: 'asns', title: 'ASN Management', permission: inbound, primary: true,
    columns: ['code', 'purchase_order_id', 'shipment_reference', 'expected_date', 'status'], filters: completed,
    create: create('Create ASN', manage, 'asns', [code, optional('externalId', 'External ID'), po, supplier,
      required('shipmentReference', 'Shipment reference'), delivery, optional('pallets', 'Pallet codes', 'codes'),
      lines('cartons', 'Carton', [code, optional('pallet', 'Pallet code')], true),
      lines('lines', 'ASN line', [poLine, uom, quantity, optional('carton', 'Carton code'), optional('pallet', 'Pallet code')])]),
    actions: [action('Cancel ASN', manage, 'asns/{id}/cancel', ['OPEN'])],
    related: ['asn-lines', 'asn-pallets', 'asn-cartons'] },
  { path: 'appointments', title: 'Dock Appointments', permission: inbound, primary: true,
    columns: ['id', 'dock_location_id', 'trailer_reference', 'starts_at', 'ends_at', 'status'],
    filters: ['SCHEDULED', 'ARRIVED', 'COMPLETED', 'CANCELLED'],
    create: create('Schedule dock appointment', manage, 'appointments', [location('dockLocationId', 'Dock', 'DOCK'), trailer,
      required('startsAt', 'Starts at', 'time'), required('endsAt', 'Ends at', 'time')]),
    actions: [action('Cancel appointment', manage, 'appointments/{id}/cancel', ['SCHEDULED'])] },
  { path: 'shipments', title: 'Inbound Shipments', permission: inbound, primary: true,
    columns: ['code', 'trailer_reference', 'dock_location_id', 'arrived_at', 'status'],
    filters: ['EXPECTED', 'ARRIVED', 'COMPLETED', 'CANCELLED'],
    create: create('Create inbound shipment', manage, 'shipments',
      [code, trailer, lookup('appointmentId', 'Appointment', 'appointments', true), asn]),
    actions: [
      action('Record arrival', manage, 'shipments/{id}/arrive', ['EXPECTED'], [location('dockLocationId', 'Dock', 'DOCK')]),
      action('Complete shipment', manage, 'shipments/{id}/complete', ['ARRIVED']),
      action('Cancel shipment', manage, 'shipments/{id}/cancel', ['EXPECTED']),
    ] },
  { path: 'receipts', title: 'Receiving Workbench', permission: inbound, primary: true,
    columns: ['code', 'purchase_order_id', 'asn_id', 'receiving_location_id', 'status'],
    filters: ['OPEN', 'PARTIAL', 'COMPLETED'],
    create: create('Open receipt', receiving, 'receipts',
      [code, po, asn, lookup('shipmentId', 'Shipment', 'shipments', true), location('receivingLocationId', 'Receiving location', 'RECEIVING')]),
    actions: [
      { ...action('RF receive', receiving, 'receipts/{id}/scan', open, [
        required('scan', 'Scan SKU or barcode', 'scanner'), poLine, lookup('asnLineId', 'ASN line', 'asn-lines', true), uom, quantity,
        select('lpnKind', 'LPN type', 'LOOSE', 'CARTON', 'PALLET'), optional('lpnCode', 'LPN code', 'scanner'),
        optional('containerCode', 'ASN carton or pallet code', 'scanner'), optional('lot', 'Lot'),
        optional('expiry', 'Expiration date', 'date'), optional('serials', 'Serial numbers', 'codes'), flag('damaged', 'Damaged stock'),
      ]), idempotent: true, match: false },
      action('Complete receipt', receiving, 'receipts/{id}/complete', ['PARTIAL']),
    ], related: ['receipt-lines'] },
  { path: 'inspections', title: 'Quality Inspection', permission: 'quality.read', primary: true,
    columns: ['id', 'receipt_id', 'receipt_line_id', 'balance_id', 'status'], filters: ['OPEN', 'PASSED', 'FAILED'],
    actions: [action('Record inspection result', 'quality.execute', 'inspections/{id}/resolve', ['OPEN'],
      [select('outcome', 'Outcome', 'PASSED', 'FAILED'), required('notes', 'Inspection notes')])],
    related: ['inspection-results'] },
  { path: 'putaway-requests', title: 'Putaway Planner', permission: 'putaway.read', primary: true,
    columns: ['id', 'balance_id', 'status', 'created_at'], filters: ['OPEN', 'ASSIGNED', 'NO_LOCATION', 'COMPLETED'],
    create: create('Plan putaway', putaway, 'putaway-requests', [balance]),
    actions: [{ ...action('Replan', putaway, 'putaway-requests', ['OPEN', 'NO_LOCATION'], [balance]), match: false }],
    related: ['putaway-candidates', 'putaway-exceptions', 'putaway-strategies'] },
  { path: 'putaway-tasks', title: 'Putaway Tasks', permission: 'putaway.read', primary: true,
    columns: ['id', 'item_code', 'lpn_code', 'quantity', 'source_code', 'destination_code', 'priority', 'status'],
    filters: ['ASSIGNED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED', 'EXCEPTION'],
    actions: [
      action('Assign to me', putaway, 'putaway-tasks/{id}/assign', ['ASSIGNED']),
      action('Start task', putaway, 'putaway-tasks/{id}/start', ['ASSIGNED']),
      action('RF putaway', putaway, 'putaway-tasks/{id}/confirm', ['IN_PROGRESS'],
        [required('lpn', 'Scan LPN', 'scanner'), required('destination', 'Scan destination', 'scanner')]),
      action('Cancel task', putaway, 'putaway-tasks/{id}/cancel', ['ASSIGNED', 'IN_PROGRESS']),
      action('Report exception', putaway, 'putaway-tasks/{id}/exception', ['ASSIGNED', 'IN_PROGRESS'], [required('notes', 'Exception notes')]),
    ] },
  { path: 'receipt-exceptions', title: 'Receiving Exceptions', permission: inbound, primary: true,
    columns: ['id', 'receipt_id', 'kind', 'detail', 'status', 'resolution'], filters: ['OPEN', 'RESOLVED'],
    actions: [action('Resolve exception', receiving, 'receipt-exceptions/{id}/resolve', ['OPEN'],
      [optional('reasonCodeId', 'Receiving reason code ID'), required('notes', 'Resolution notes')])] },
  { path: 'inventory-balances', title: 'Inventory Balances', permission: 'inventory.read', primary: true,
    columns: ['id', 'item_code', 'lpn_code', 'location_code', 'lot_code', 'quantity', 'status', 'allocation_eligible'],
    filters: ['AVAILABLE', 'QUARANTINE', 'BLOCKED'], related: ['inventory-transactions'] },
  { path: 'inventory-transactions', title: 'Inventory Transactions', permission: 'inventory.read', primary: true,
    columns: ['action', 'item_code', 'lpn_code', 'from_location_id', 'to_location_id', 'quantity', 'to_status', 'created_at'],
    filters: ['RECEIVE', 'MOVE', 'RESTATUS'] },
  { path: 'policy-revisions', title: 'Receiving Policies', permission: inbound, primary: true,
    columns: ['revision', 'over_receipt_percent', 'under_receipt', 'require_asn', 'require_inspection', 'created_at'],
    related: ['location-profiles', 'putaway-strategies'] },
  { path: 'location-profiles', title: 'Operating Locations', permission: inbound, primary: true,
    columns: ['code', 'kind', 'capacity', 'weight_capacity_g', 'volume_capacity_mm3', 'temperature_c', 'priority', 'status'],
    filters: ['ACTIVE', 'INACTIVE'] },
  { path: 'putaway-strategies', title: 'Putaway Strategies', permission: 'putaway.read',
    columns: ['code', 'ordering', 'status', 'version'], filters: ['ACTIVE', 'INACTIVE'],
    create: create('Configure strategy', policy, 'putaway-strategies', putawayStrategyFields),
    actions: [action('Deactivate strategy', policy, 'putaway-strategies/{id}/deactivate', ['ACTIVE'])],
    related: ['putaway-rules'] },
  { path: 'purchase-order-lines', title: 'Purchase Order Lines', permission: inbound,
    columns: ['id', 'purchase_order_id', 'line_number', 'item_id', 'uom', 'ordered_base', 'received_base'] },
  { path: 'delivery-schedules', title: 'Delivery Schedules', permission: inbound,
    columns: ['id', 'purchase_order_line_id', 'delivery_date', 'quantity'] },
  { path: 'asn-lines', title: 'ASN Lines', permission: inbound,
    columns: ['id', 'asn_id', 'purchase_order_line_id', 'item_id', 'carton_id', 'pallet_id', 'expected_base', 'received_base'] },
  { path: 'asn-cartons', title: 'ASN Cartons', permission: inbound, columns: ['id', 'asn_id', 'code', 'pallet_id'] },
  { path: 'asn-pallets', title: 'ASN Pallets', permission: inbound, columns: ['id', 'asn_id', 'code'] },
  { path: 'receipt-lines', title: 'Receipt Lines', permission: inbound,
    columns: ['id', 'receipt_id', 'item_id', 'scanned_code', 'uom', 'base_quantity', 'disposition'] },
  { path: 'inspection-results', title: 'Inspection Results', permission: 'quality.read',
    columns: ['id', 'inspection_id', 'outcome', 'notes', 'created_at'] },
  { path: 'putaway-candidates', title: 'Putaway Candidates', permission: 'putaway.read',
    columns: ['request_id', 'attempt', 'location_id', 'priority', 'eligible', 'reason'] },
  { path: 'putaway-exceptions', title: 'Putaway Exceptions', permission: 'putaway.read',
    columns: ['request_id', 'task_id', 'kind', 'detail', 'created_at'] },
  { path: 'putaway-rules', title: 'Putaway Zone Rules', permission: 'putaway.read',
    columns: ['strategy_id', 'zone_id', 'priority', 'status'] },
]

export const views = all
export const policyFields = [
  { ...required('overReceiptPercent', 'Over-receipt tolerance (%)', 'quantity'), initial: '0' },
  select('underReceipt', 'Under-receipt handling', 'BLOCK', 'EXCEPTION'),
  flag('requireAsn', 'Require ASN'), flag('requireInspection', 'Require inspection'), flag('requireLot', 'Require lot'),
  flag('requireSerial', 'Require serial numbers'), required('minExpiryDays', 'Minimum days to expiration', 'quantity'),
  flag('allowItemMix', 'Allow item mixing'), flag('allowLotMix', 'Allow lot mixing'),
  select('putawayOrder', 'Putaway ordering', 'PRIORITY', 'CONSOLIDATE'),
  required('defaultPriority', 'Task priority', 'quantity'),
]
export const profileFields = [
  select('kind', 'Location type', 'DOCK', 'RECEIVING', 'STORAGE'), select('status', 'Status', 'ACTIVE', 'INACTIVE'),
  optional('capacity', 'Capacity in base units', 'quantity'), optional('weightCapacityG', 'Weight capacity (g)', 'quantity'),
  optional('volumeCapacityMm3', 'Volume capacity (mm³)', 'quantity'), optional('temperatureC', 'Temperature (°C)', 'quantity'),
  flag('hazmatAllowed', 'Allow hazardous material'), required('priority', 'Priority', 'quantity'),
]
