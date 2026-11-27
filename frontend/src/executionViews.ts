import type { Action, Field, View } from './inboundViews'

const read = 'execution.read'
const assign = 'execution.assign'
const replenish = 'execution.replenish'
const pick = 'execution.pick'
const resolve = 'execution.resolve'
const pack = 'execution.pack'
const reopen = 'execution.reopen'
const configure = 'execution.configure'
const stage = 'execution.stage'
const reprint = 'execution.reprint'

const field = (name: string, label: string, type?: Field['type'], optional = false): Field => ({ name, label, type, optional })
const lookup = (name: string, label: string, reference: string, options: Partial<Field> = {}): Field =>
  ({ name, label, reference, ...options })
const selector = (name: string, label: string, ...choices: string[]): Field => ({ name, label, choices, initial: choices[0] })
const hidden = (name: string, rowKey: string): Field => ({ name, rowKey, label: '', hidden: true })
const reason = field('reason', 'Reason', 'textArea')
const notes = field('notes', 'Resolution notes', 'textArea')
const quantity = field('quantity', 'Base quantity', 'quantity')
const serials = field('serials', 'Serial numbers', 'codes', true)
const packUnit = selector('packaging', 'Packaging unit', 'EACH', 'CASE', 'PALLET')
const statuses = ['BLOCKED', 'READY', 'ASSIGNED', 'IN_PROGRESS', 'HELD', 'EXCEPTION', 'COMPLETED', 'CANCELLED']
const shortReasons = ['MISSING_STOCK', 'DAMAGED', 'WRONG_LOCATION', 'INVALID_LPN', 'INSUFFICIENT', 'BARCODE_MISMATCH', 'LOT_SERIAL_MISMATCH']

function action(label: string, permission: string, route: string, fields: Field[] = [], more: Partial<Action> = {}): Action {
  return { label, permission, route, fields, ...more }
}
function operation(path: string, navigationId: string, title: string, columns: string[], options: Partial<View> = {}): View {
  return { path, navigationId, title, permission: read, columns, primary: true, detail: true, ...options }
}
function related(path: string, title: string, columns: string[], options: Partial<View> = {}): View {
  return { path, title, columns, permission: read, detail: true, ...options }
}

const taskColumns = ['id', 'wave_code', 'task_type', 'status', 'priority', 'assigned_worker', 'item_code', 'source_location',
  'source_lpn', 'lot_code', 'picking_method', 'quantity', 'base_uom']
const taskActions = [
  action('Assign worker', assign, 'tasks/{id}/assign', [field('workerId', 'Worker ID', 'quantity'), field('priority', 'Priority', 'quantity', true)],
    { states: ['READY', 'ASSIGNED'] }),
  action('Hold task', assign, 'tasks/{id}/hold', [], { states: ['READY', 'ASSIGNED', 'IN_PROGRESS'] }),
  action('Resume task', assign, 'tasks/{id}/resume', [], { states: ['HELD'] }),
  ...[['PICK', 'pick', pick], ['REPLENISH', 'replenishment', replenish]].flatMap(([type, label, permission]) => [
    action('Claim ' + label, permission, 'tasks/{id}/claim', [], { states: ['READY'], requires: { task_type: type } }),
    action('Start ' + label, permission, 'tasks/{id}/start', [],
      { states: ['ASSIGNED'], requires: { task_type: type }, ownerField: 'assigned_actor_id' }),
    action('Report ' + label + ' exception', permission, 'tasks/{id}/exception',
      [field('code', 'Exception code'), field('description', 'Description', 'textArea')],
      { states: ['IN_PROGRESS'], requires: { task_type: type }, ownerField: 'assigned_actor_id' }),
  ]),
]
const pickActions = [
  ...taskActions,
  action('RF confirm pick', pick, 'tasks/{id}/pick', [
    field('sourceLocation', 'Scan source location', 'scanner'), field('sourceLpn', 'Scan source LPN', 'scanner'),
    field('item', 'Scan SKU or barcode', 'scanner'), field('lot', 'Scan lot', 'scanner', true),
    field('tote', 'Scan destination tote', 'scanner'), quantity, serials,
  ], { states: ['IN_PROGRESS'], ownerField: 'assigned_actor_id', idempotent: true }),
  action('Report short pick', pick, 'tasks/{id}/short', [
    selector('reason', 'Discrepancy', ...shortReasons), field('description', 'Description', 'textArea'),
  ], { states: ['IN_PROGRESS'], ownerField: 'assigned_actor_id', idempotent: true }),
]
const createTote = action('Create pick tote', pick, 'pick-containers', [
  field('code', 'Tote identifier'), lookup('orderId', 'Order', 'committed-orders'),
  lookup('locationId', 'Pick buffer', 'locations', { referenceId: 'location_id', referenceQuery: { status: 'PICK_BUFFER' } }),
], { match: false, idempotent: true })
const groupedActions = pickActions.map(entry => ({ ...entry, route: entry.route.replace('{id}', '{taskId}'), match: 'task_version',
  fields: entry.route.endsWith('/pick') ? [...(entry.fields ?? []), hidden('groupId', 'group_id')] : entry.fields }))
const pickQueue = { parent: 'tasks', query: { taskType: 'PICK' }, filters: statuses, actions: pickActions }
const locationFields = [
  selector('kind', 'Location type', 'PICK_BUFFER', 'PACK_STATION', 'STAGING'), field('capacity', 'Base unit capacity', 'quantity'),
  field('hazmatAllowed', 'Hazardous stock allowed', 'flag'), field('active', 'Active', 'flag'),
  field('routeCode', 'Route code', undefined, true), field('destinationCode', 'Destination code', undefined, true),
]
const cartonTypeFields = [
  field('code', 'Carton type code'), field('lengthMm', 'Internal length (mm)', 'quantity'), field('widthMm', 'Internal width (mm)', 'quantity'),
  field('heightMm', 'Internal height (mm)', 'quantity'), field('tareG', 'Tare (g)', 'quantity'),
  field('maxGrossG', 'Maximum gross weight (g)', 'quantity'), field('maxUtilization', 'Maximum utilization (0–1)', 'quantity'),
  field('hazmatAllowed', 'Hazardous stock allowed', 'flag'), field('active', 'Active', 'flag'),
]
const stagingLocation = lookup('destinationLocationId', 'Staging location', 'locations',
  { referenceId: 'location_id', referenceQuery: { status: 'STAGING' } })
const createLocation = action('Configure execution location', configure, 'locations/{id}', [
  lookup('locationId', 'Facility location', 'facility-locations'), ...locationFields,
], { method: 'PUT', routeField: 'locationId' })

export const executionViews: View[] = [
  operation('dashboard', 'EXECUTION_TASK_DASHBOARD', 'Task Dashboard', ['task_type', 'status', 'task_count'],
    { detail: false, related: ['tasks', 'exceptions', 'dependencies', 'diagnostics'] }),
  operation('tasks', 'EXECUTION_TASK_QUEUE', 'Task Queue', taskColumns, { filters: statuses, actions: taskActions, related: ['history'] }),
  operation('replenishment-planner', 'EXECUTION_REPLENISHMENT_PLANNER', 'Replenishment Planner', taskColumns, {
    parent: 'tasks', query: { taskType: 'PICK' }, filters: statuses, related: ['replenishment', 'pick-faces', 'dependencies'],
    actions: [action('Plan replenishment', replenish, 'replenishment', [
      hidden('pickTaskId', 'id'), lookup('destinationLocationId', 'Pick face', 'pick-faces'),
    ], { states: ['READY'], idempotent: true })],
  }),
  operation('replenishment-tasks', 'EXECUTION_REPLENISHMENT_TASKS', 'Replenishment Tasks', taskColumns, {
    parent: 'tasks', query: { taskType: 'REPLENISH' }, filters: statuses, actions: taskActions, related: ['replenishment'],
  }),
  operation('picking', 'EXECUTION_PICKING_WORKBENCH', 'Picking Workbench', taskColumns,
    { ...pickQueue, create: createTote, related: ['pick-containers', 'pick-confirmations', 'short-picks'] }),
  operation('groups', 'EXECUTION_PICK_LISTS', 'Pick Lists', ['code', 'kind', 'wave_id', 'zone_id'], {
    filters: ['LIST', 'BATCH', 'ZONE'], related: ['group-members'],
    create: action('Create pick list or batch', assign, 'groups', [
      field('code', 'Group code'), lookup('waveId', 'Wave', 'waves'), selector('kind', 'Grouping method', 'LIST', 'BATCH', 'ZONE'),
      lookup('zoneId', 'Zone', 'zones', { optional: true }),
      { name: 'taskIds', label: 'Pick task', type: 'lines', flatten: 'taskId',
        children: [lookup('taskId', 'Task', 'tasks', { referenceQuery: { taskType: 'PICK' } })] },
    ], { match: false }),
  }),
  operation('rf-picking', 'EXECUTION_RF_PICKING', 'RF Picking Terminal', taskColumns, { ...pickQueue, create: createTote }),
  operation('short-picks', 'EXECUTION_SHORT_PICKS', 'Short-Pick Exceptions', ['task_id', 'reason', 'description', 'quantity', 'status'], {
    filters: ['OPEN', 'RESOLVED'], related: ['short-pick-history'],
    actions: [action('Resolve discrepancy', resolve, 'short-picks/{id}/resolve', [
      selector('action', 'Disposition', 'RETRY', 'RECOUNT', 'REALLOCATE', 'REPLENISH', 'BACKORDER'), notes,
      field('referenceId', 'Count plan, replacement balance or pick face ID', 'quantity', true),
      lookup('backorderReasonId', 'Backorder reason', 'reasons', { optional: true, referenceQuery: { status: 'OTHER' } }),
      lookup('holdReasonId', 'Stock hold reason', 'reasons', { optional: true, referenceQuery: { status: 'HOLD' } }),
    ], { states: ['OPEN'], idempotent: true })],
  }),
  operation('packing-sessions', 'EXECUTION_PACKING_WORKBENCH', 'Packing Workbench', ['id', 'station_code', 'order_code', 'status', 'actor_id'], {
    related: ['cartons', 'cartonization', 'pick-confirmations', 'packing-exceptions'], filters: ['OPEN', 'CLOSED'],
    create: action('Start packing session', pack, 'packing-sessions', [
      lookup('stationLocationId', 'Packing station', 'locations', { referenceId: 'location_id', referenceQuery: { status: 'PACK_STATION' } }),
      lookup('orderId', 'Order', 'committed-orders'),
    ], { match: false, idempotent: true }),
    actions: [action('Close packing session', pack, 'packing-sessions/{id}/close', [], { states: ['OPEN'], ownerField: 'actor_id' })],
  }),
  operation('station-management', 'EXECUTION_PACKING_STATIONS', 'Packing Stations',
    ['location_code', 'kind', 'capacity', 'hazmat_allowed', 'active'], {
      parent: 'locations', query: { status: 'PACK_STATION' }, related: ['locations', 'carton-types'],
      create: createLocation, actions: [action('Edit execution location', configure, 'locations/{id}', locationFields, { method: 'PUT' })],
    }),
  operation('cartonization', 'EXECUTION_CARTONIZATION', 'Cartonization', ['id', 'session_id', 'recommended_type_id', 'created_at'], {
    related: ['cartonization-candidates', 'carton-types'],
    create: action('Evaluate carton types', pack, 'cartonization', [
      lookup('sessionId', 'Packing session', 'packing-sessions', { referenceQuery: { status: 'OPEN' } }),
      { name: 'lines', label: 'Picked line', type: 'lines',
        children: [lookup('pickConfirmationId', 'Pick confirmation', 'pick-confirmations'), quantity, packUnit] },
    ], { match: false }),
  }),
  operation('cartons', 'EXECUTION_CARTON_MANAGEMENT', 'Carton Management',
    ['code', 'barcode', 'order_code', 'type_code', 'location_code', 'status', 'packed_units', 'seal_code'], {
      filters: ['OPEN', 'SEALED', 'STAGED'], related: ['carton-contents', 'carton-history', 'packing-exceptions', 'labels', 'staging'],
      create: action('Create carton', pack, 'cartons', [
        field('code', 'Carton identifier'), lookup('sessionId', 'Packing session', 'packing-sessions', { referenceQuery: { status: 'OPEN' } }),
        lookup('cartonTypeId', 'Carton type', 'carton-types'), field('manualReason', 'Authorized manual packing reason', 'textArea', true),
      ], { match: false, idempotent: true }),
      actions: [
        action('RF pack item', pack, 'cartons/{id}/pack', [
          field('tote', 'Scan picked tote', 'scanner'), field('item', 'Scan SKU or barcode', 'scanner'),
          lookup('pickConfirmationId', 'Pick confirmation', 'pick-confirmations'), quantity, packUnit, serials,
        ], { states: ['OPEN'], idempotent: true }),
        action('Close and seal carton', pack, 'cartons/{id}/seal', [
          field('seal', 'Scan seal', 'scanner'), field('weightG', 'Measured gross weight (g)', 'quantity'),
          field('lengthMm', 'External length (mm)', 'quantity'), field('widthMm', 'External width (mm)', 'quantity'),
          field('heightMm', 'External height (mm)', 'quantity'),
        ], { states: ['OPEN'], idempotent: true }),
        action('Reopen carton', reopen, 'cartons/{id}/reopen', [reason], { states: ['SEALED'], idempotent: true }),
        action('Report packing exception', pack, 'cartons/{id}/exception',
          [field('code', 'Exception code'), field('description', 'Description', 'textArea')], { states: ['OPEN'] }),
        action('Assign staging', stage, 'staging', [hidden('cartonId', 'id'), stagingLocation], { states: ['SEALED'], idempotent: true }),
      ],
    }),
  operation('labels', 'EXECUTION_LABEL_MANAGEMENT', 'Label Management', ['barcode', 'task_id', 'carton_id', 'created_at'], {
    related: ['label-history'],
    creates: [
      action('Generate pick label', pick, 'labels', [lookup('taskId', 'Pick task', 'tasks', { referenceQuery: { taskType: 'PICK' } })],
        { match: false, idempotent: true }),
      action('Generate carton label', pack, 'labels', [lookup('cartonId', 'Carton', 'cartons')], { match: false, idempotent: true }),
    ],
    actions: [action('Reprint label', reprint, 'labels/{id}/reprint', [reason], { match: false, idempotent: true })],
  }),
  operation('staging', 'EXECUTION_STAGING_WORKBENCH', 'Staging Workbench', ['carton_code', 'destination', 'quantity', 'status'], {
    filters: ['ASSIGNED', 'CONFIRMED', 'CANCELLED'], related: ['cartons', 'staging-history'],
    actions: [
      action('RF confirm staging', stage, 'staging/{id}/confirm', [field('carton', 'Scan carton', 'scanner'),
        field('destination', 'Scan staging location', 'scanner')], { states: ['ASSIGNED'], idempotent: true }),
      action('Cancel staging assignment', stage, 'staging/{id}/cancel', [reason], { states: ['ASSIGNED'], idempotent: true }),
    ],
  }),
  operation('wave-progress', 'EXECUTION_WAVE_MONITOR', 'Wave Execution Monitor', ['code', 'status', 'allocated_quantity', 'picked_quantity',
    'packed_quantity', 'staged_quantity', 'blocked_tasks', 'task_exceptions', 'observed_at'], { related: ['diagnostics', 'history'] }),
  operation('history', 'EXECUTION_HISTORY', 'Execution History',
    ['task_id', 'action', 'previous_status', 'status', 'actor_id', 'correlation_id', 'created_at']),
  related('replenishment', 'Replenishment Requests', ['id', 'wave_code', 'source_location', 'destination', 'quantity', 'task_status', 'status'], {
    related: ['replenishment-history'],
    actions: [
      action('RF confirm replenishment', replenish, 'replenishment/{id}/confirm', [
        field('sourceLocation', 'Scan reserve location', 'scanner'), field('sourceLpn', 'Scan source LPN', 'scanner'),
        field('destination', 'Scan pick face', 'scanner'), field('destinationLpn', 'Scan destination LPN', 'scanner'), serials,
      ], { states: ['PLANNED'], requires: { task_status: 'IN_PROGRESS' }, ownerField: 'assigned_actor_id', idempotent: true }),
      action('Cancel replenishment', resolve, 'replenishment/{id}/cancel', [reason], { states: ['PLANNED'], idempotent: true }),
    ],
  }),
  related('locations', 'Execution Locations', ['location_code', 'kind', 'capacity', 'route_code', 'destination_code', 'active'], {
    create: createLocation, actions: [action('Edit execution location', configure, 'locations/{id}', locationFields, { method: 'PUT' })],
  }),
  related('carton-types', 'Carton Types', ['code', 'length_mm', 'width_mm', 'height_mm', 'max_gross_g', 'active'], {
    create: action('Add carton type', configure, 'carton-types', cartonTypeFields, { method: 'PUT' }),
    actions: [action('Edit carton type', configure, 'carton-types', cartonTypeFields, { method: 'PUT' })],
  }),
  related('group-members', 'Grouped Picks', ['position', 'task_id', 'source_location', 'item_code', 'quantity', 'status'],
    { filters: statuses, actions: groupedActions }),
  related('pick-faces', 'Pick Faces', ['code', 'name']),
  related('dependencies', 'Task Dependencies', ['task_id', 'prerequisite_id', 'status', 'cancelled_at']),
  related('exceptions', 'Work Exceptions', ['task_id', 'code', 'description', 'correlation_id']),
  related('pick-containers', 'Pick Totes', ['code', 'order_id', 'location_code', 'status'], { create: createTote }),
  related('pick-confirmations', 'Pick Confirmations', ['id', 'task_id', 'container_id', 'scanned_item', 'quantity', 'base_uom'], {
    related: ['pick-reversals'],
    actions: [action('Reverse unpacked pick', resolve, 'pick-confirmations/{id}/reverse', [reason, serials],
      { states: ['IN_PROGRESS', 'COMPLETED'], match: 'task_version', idempotent: true })],
  }),
  related('pick-reversals', 'Pick Reversals', ['confirmation_id', 'quantity', 'reason', 'correlation_id', 'created_at']),
  related('short-pick-history', 'Recovery History', ['short_pick_id', 'action', 'notes', 'correlation_id']),
  related('cartonization-candidates', 'Carton Candidates', ['plan_id', 'type_code', 'verdict', 'gross_g', 'volume_mm3', 'required_length_mm']),
  related('carton-contents', 'Carton Contents', ['carton_id', 'item_code', 'quantity', 'base_uom', 'packaging'], {
    actions: [action('Return content to tote', reopen, 'cartons/{cartonId}/contents/{id}/reverse', [reason, serials],
      { states: ['OPEN'], match: 'carton_version', idempotent: true })],
  }),
  related('carton-history', 'Carton Lifecycle', ['carton_id', 'action', 'status', 'notes', 'created_at']),
  related('packing-exceptions', 'Packing Exceptions', ['carton_id', 'code', 'description', 'correlation_id']),
  related('label-history', 'Label History', ['request_id', 'action', 'reason', 'actor_id', 'created_at']),
  related('replenishment-history', 'Replenishment History', ['request_id', 'destination_balance_id', 'quantity', 'created_at']),
  related('staging-history', 'Staging History', ['assignment_id', 'quantity', 'actor_id', 'created_at']),
  related('diagnostics', 'Execution Diagnostics', ['code', 'entity_type', 'reference_id', 'detail', 'observed_at', 'correlation_id'],
    { permission: 'execution.diagnostics' }),
]
