import type { Action, Field, View } from './inboundViews'

const read = 'shipping.read'
const plan = 'shipping.plan'
const loadPlan = 'shipping.load_plan'
const yard = 'shipping.yard'
const verify = 'shipping.verify'
const documents = 'shipping.documents'
const configure = 'shipping.configure'
const diagnostic = 'shipping.diagnostics'

const field = (name: string, label: string, type?: Field['type'], optional = false): Field =>
  ({ name, label, type, optional })
const lookup = (name: string, label: string, reference: string, referenceStatus?: string, optional = false): Field =>
  ({ name, label, reference, referenceStatus, optional })
const choice = (name: string, label: string, ...choices: string[]): Field => ({ name, label, choices, initial: choices[0] })
const list = (name: string, label: string, value: Field): Field =>
  ({ name, label, type: 'lines', flatten: value.name, children: [value] })

const action = (label: string, permission: string, route: string, fields: Field[] = [], options: Partial<Action> = {}): Action =>
  ({ label, permission, route, fields, ...options })
const page = (path: string, id: string, title: string, columns: string[], options: Partial<View> = {}): View =>
  ({ path, navigationId: 'OUTBOUND_' + id, title, columns, permission: read, primary: true, detail: true, ...options })
const evidence = (path: string, title: string, columns: string[], options: Partial<View> = {}): View =>
  ({ path, title, columns, permission: read, detail: true, ...options })

const reason = field('reason', 'Reason', 'textArea')
const windowFields = [field('startsAt', 'Window start (local time)', 'time'), field('endsAt', 'Window end (local time)', 'time')]
const carrier = lookup('carrierId', 'Carrier', 'carriers', 'ACTIVE')
const seal = field('seal', 'Seal number', 'scanner', true)
const ship = ['code', 'status', 'carrier_code', 'route_code', 'destination_code', 'priority', 'starts_at',
  'ends_at', 'staged_quantity', 'loaded_quantity', 'shipped_quantity']
const shipStates = ['PLANNED', 'CONFIRMED', 'CANCELLED']
const load = ['code', 'status', 'trailer_code', 'dock_code', 'destination_code', 'starts_at', 'ends_at', 'staged_quantity',
  'loaded_quantity', 'verified_quantity', 'shipped_quantity', 'verification_id', 'passed']
const loadStates = ['OPEN', 'CLOSED', 'DISPATCHED', 'CANCELLED']
const loadEvidence = ['shipments', 'load-assignments', 'scan-history', 'verifications', 'closures', 'seals', 'departures']
const shipmentEvidence = ['shipment-cartons', 'shipment-lines', 'confirmations', 'shipment-history', 'tracking-history', 'confirmation-failures']
const shipmentIds = list('shipmentIds', 'Planned shipment', lookup('shipmentId', 'Shipment', 'shipments', 'PLANNED'))
const createLoadBase = [field('code', 'Load code'), lookup('appointmentId', 'Active outbound dock appointment', 'appointments', 'ARRIVED')]
const scan = [field('trailer', 'Scan trailer', 'scanner'), field('dock', 'Scan dock', 'scanner'), field('carton', 'Scan carton or pallet', 'scanner')]
const exactId = (name: string, label: string, reference: string): Field =>
  ({ ...lookup(name, label, reference), referenceScoped: true })
const exceptionCodes = ['MISSING_CARTON', 'UNEXPECTED_CARTON', 'INCORRECT_CARTON', 'INCORRECT_TRAILER', 'CAPACITY',
  'INCOMPLETE_SHIPMENT', 'DAMAGED', 'CLOSURE_FAILURE', 'CONFIRMATION_FAILURE', 'DUPLICATE_CONFIRMATION', 'DISPATCH_FAILURE']
const diagnosticCodes = ['MISSING_STAGED_CARTON', 'MULTIPLE_ACTIVE_LOADS', 'INCOMPLETE_LOADING', 'TRAILER_CLOSURE_FAILURE',
  'MISSING_SHIPMENT_CONFIRMATION', 'SHIPPED_WITHOUT_DEDUCTION', 'DEDUCTION_WITHOUT_CONFIRMATION', 'OUTSTANDING_RESERVATION_AFTER_SHIP',
  'INCONSISTENT_FULFILLMENT', 'INCOMPLETE_WAVE_EXECUTION', 'MISSING_SHIPMENT_OUTBOX', 'CONFIRMED_WITHOUT_DISPATCH']
const gateFields = [field('active', 'Active', 'flag')]
export const policyFields = [field('allowPartial', 'Allow partial shipment', 'flag'), field('requireSeal', 'Require seal', 'flag'),
  field('requireManifest', 'Require dispatch manifest', 'flag')]

export const shippingViews: View[] = [
  page('dashboard', 'SHIPPING_DASHBOARD', 'Shipping Dashboard', ['status', 'shipments', 'staged_quantity', 'loaded_quantity', 'shipped_quantity'],
    { detail: false, related: ['order-progress', 'departures', 'policies'] }),
  page('shipments', 'SHIPMENT_PLANNER', 'Shipment Planner', ship, {
    filters: shipStates, related: ['shipment-details', 'staged-cartons'],
    create: action('Create shipment', plan, 'shipments', [field('code', 'Shipment code'), carrier,
      ...windowFields, field('allowPartial', 'Allow partial shipment', 'flag'), field('priority', 'Priority', 'quantity', true),
      list('cartonIds', 'Carton', lookup('cartonId', 'Staged carton', 'staged-cartons'))], { match: false, idempotent: true }),
    actions: [action('Cancel shipment', plan, 'shipments/{id}/cancel', [reason], { states: ['PLANNED'] })],
  }),
  page('shipment-details', 'SHIPMENT_DETAILS', 'Shipment Details', ship,
    { parent: 'shipments', filters: shipStates, related: shipmentEvidence }),
  page('loads', 'LOAD_PLANNER', 'Load Planner', load, {
    filters: loadStates, related: ['load-details', 'appointments'],
    creates: [
      action('Create manual load', loadPlan, 'loads', [...createLoadBase, shipmentIds], { match: false, idempotent: true }),
      action('Create rule-based load', loadPlan, 'loads', [...createLoadBase, field('route', 'Route code', undefined, true),
        field('destination', 'Destination code'), field('serviceLevel', 'Service level'), field('maxShipments', 'Maximum shipments', 'quantity')],
      { match: false, idempotent: true, group: { name: 'rule', fields: ['route', 'destination', 'serviceLevel', 'maxShipments'] } }),
    ],
    actions: [
      action('Assign shipments', loadPlan, 'loads/{id}/assign', [shipmentIds], { states: ['OPEN'], idempotent: true }),
      action('Cancel load', loadPlan, 'loads/{id}/cancel', [reason], { states: ['OPEN'] }),
    ],
  }),
  page('load-details', 'LOAD_DETAILS', 'Load Details', load, { parent: 'loads', filters: loadStates, related: loadEvidence }),
  page('trailers', 'TRAILER_MANAGEMENT', 'Trailer Management', ['code', 'carrier_code', 'equipment', 'max_weight_g', 'max_volume_mm3', 'active'], {
    filters: ['DRY', 'REEFER', 'FLATBED'], related: ['visits', 'gates'],
    creates: [
      action('Register trailer', yard, 'trailers', [field('code', 'Trailer code'), carrier, choice('equipment', 'Equipment', 'DRY', 'REEFER', 'FLATBED'),
        field('maxWeightG', 'Capacity (g)', 'quantity'), field('maxVolumeMm3', 'Capacity (mm³)', 'quantity'),
        field('lengthMm', 'Interior length (mm)', 'quantity'), field('widthMm', 'Interior width (mm)', 'quantity'),
        field('heightMm', 'Interior height (mm)', 'quantity'), field('hazmatAllowed', 'Hazardous material allowed', 'flag'),
        field('palletAllowed', 'Pallets allowed', 'flag')], { match: false }),
      action('Record trailer arrival', yard, 'visits', [lookup('trailerId', 'Trailer', 'trailers'), lookup('gateId', 'Arrival gate', 'gates'),
        field('temperatureC', 'Measured temperature (°C)', 'quantity', true)], { match: false, idempotent: true }),
    ],
  }),
  page('appointments', 'DOCK_SCHEDULE', 'Outbound Dock Schedule',
    ['dock_code', 'trailer_reference', 'starts_at', 'ends_at', 'status'], {
      filters: ['SCHEDULED', 'ARRIVED', 'COMPLETED', 'CANCELLED'],
      create: action('Schedule outbound dock', yard, 'appointments', [lookup('visitId', 'Trailer visit', 'visits'),
        lookup('dockLocationId', 'Outbound dock', 'docks'), ...windowFields], { match: false }),
      actions: [
        action('Activate dock assignment', yard, 'appointments/{id}/activate', [], { states: ['SCHEDULED'] }),
        action('Release dock assignment', yard, 'appointments/{id}/release', [], { states: ['SCHEDULED', 'ARRIVED'] }),
      ],
    }),
  page('rf-loading', 'RF_LOADING', 'RF Loading Terminal', load, {
    parent: 'loads', filters: loadStates, related: ['load-assignments', 'scan-history'],
    actions: [
      action('RF load carton', 'shipping.load', 'loads/{id}/rf/load', scan, { states: ['OPEN'], idempotent: true }),
      action('RF unload carton', 'shipping.unload', 'loads/{id}/rf/unload', [...scan, reason], { states: ['OPEN'], idempotent: true }),
    ],
  }),
  page('load-verification', 'LOAD_VERIFICATION', 'Load Verification', load, {
    parent: 'loads', filters: loadStates, related: ['verifications', 'exceptions', 'load-assignments'],
    actions: [
      action('Verify load', verify, 'loads/{id}/verify', [], { states: ['OPEN'] }),
      action('Report loading exception', 'shipping.load', 'loads/{id}/exceptions', [choice('code', 'Exception code', ...exceptionCodes),
        field('description', 'Description', 'textArea'), { ...exactId('assignmentId', 'Carton assignment', 'load-assignments'), optional: true }],
      { states: ['OPEN', 'CLOSED'] }),
      action('Authorize short shipment', verify, 'loads/{id}/short', [exactId('assignmentId', 'Carton assignment', 'load-assignments'), reason],
        { states: ['OPEN'], idempotent: true }),
    ],
  }),
  page('trailer-closure', 'TRAILER_CLOSURE', 'Trailer Closure', load, {
    parent: 'loads', filters: loadStates, related: ['verifications', 'closures', 'seals'],
    actions: [
      action('Close trailer', 'shipping.close', 'loads/{id}/close', [{ ...exactId('verificationId', 'Passing verification', 'verifications'),
        rowKey: 'verification_id' }, seal], { states: ['OPEN'], idempotent: true }),
      action('Reopen trailer', 'shipping.reopen', 'loads/{id}/reopen', [reason], { states: ['CLOSED'], idempotent: true }),
    ],
  }),
  page('shipment-confirmation', 'SHIPMENT_CONFIRMATION', 'Shipment Confirmation', ship, {
    parent: 'shipments', query: { status: 'PLANNED' }, related: ['confirmations', 'confirmation-failures'],
    actions: [action('Confirm shipment', 'shipping.confirm', 'shipments/{id}/confirm',
      [field('confirmed', 'Confirm that physical stock should be deducted', 'flag')], { states: ['PLANNED'], idempotent: true })],
  }),
  page('dispatch', 'DISPATCH_WORKBENCH', 'Dispatch Workbench', load, {
    parent: 'loads', filters: loadStates, related: ['departures', 'documents'],
    actions: [action('Dispatch trailer', 'shipping.dispatch', 'loads/{id}/dispatch', [lookup('gateId', 'Departure gate', 'gates'), seal],
      { states: ['CLOSED'], idempotent: true })],
  }),
  page('documents', 'SHIPPING_DOCUMENTS', 'Shipping Documents', ['document_type', 'load_id', 'shipment_id', 'revision', 'created_at'], {
    create: action('Generate internal document', documents, 'documents', [lookup('loadId', 'Load', 'loads'),
      lookup('shipmentId', 'Limit to a shipment', 'shipments', undefined, true),
      choice('documentType', 'Document type', 'LOAD_MANIFEST', 'CARTON_MANIFEST', 'PACKING_LIST', 'SHIPMENT_SUMMARY',
        'DISPATCH_SUMMARY', 'BILL_OF_LADING_DRAFT')], { match: false, idempotent: true }),
  }),
  page('exceptions', 'SHIPPING_EXCEPTIONS', 'Shipping Exceptions', ['load_id', 'shipment_id', 'code', 'description', 'status', 'correlation_id'], {
    filters: ['OPEN', 'RESOLVED'], related: ['confirmation-failures', 'scan-history'],
    actions: [action('Resolve shipping exception', verify, 'exceptions/{id}/resolve', [reason], { states: ['OPEN'] })],
  }),
  page('shipment-history', 'SHIPMENT_HISTORY', 'Shipment History', ['shipment_id', 'action', 'status', 'actor_id', 'created_at', 'correlation_id'],
    { related: ['tracking-history'] }),
  page('diagnostics', 'SHIPPING_DIAGNOSTICS', 'Shipping Diagnostics', ['code', 'entity_type', 'reference_id', 'detail', 'observed_at', 'correlation_id'],
    { permission: diagnostic, filters: diagnosticCodes }),
  evidence('order-progress', 'Order Shipping Progress', ['code', 'status', 'shipped_quantity', 'outstanding_quantity', 'backordered_quantity', 'cancelled_quantity']),
  evidence('staged-cartons', 'Confirmed Staged Cartons', ['code', 'order_code', 'quantity', 'status']),
  evidence('shipment-cartons', 'Shipment Cartons', ['code', 'barcode', 'active', 'status']),
  evidence('shipment-lines', 'Shipment Lines', ['order_code', 'line_reference', 'item_code', 'quantity', 'base_uom', 'active']),
  evidence('load-assignments', 'Load Assignments', ['carton_code', 'shipment_code', 'quantity', 'task_id', 'status']),
  evidence('scan-history', 'Loading Scan History', ['load_id', 'action', 'trailer', 'dock', 'carton', 'accepted', 'diagnostic_code', 'actor_id', 'created_at']),
  evidence('visits', 'Trailer Visits', ['trailer_code', 'status', 'arrival_gate_id', 'arrived_at', 'departed_at'], { related: ['visit-history'] }),
  evidence('visit-history', 'Trailer Visit History', ['visit_id', 'action', 'actor_id', 'created_at', 'correlation_id']),
  evidence('gates', 'Gates', ['code', 'active', 'version'], {
    create: action('Configure gate', yard, 'gates/{id}', [lookup('locationId', 'Gate facility location', 'facility-locations'), ...gateFields],
      { method: 'PUT', routeField: 'locationId' }),
    actions: [action('Edit gate', yard, 'gates/{id}', [{ name: 'locationId', label: '', hidden: true }, ...gateFields],
      { method: 'PUT', routeField: 'locationId' })],
  }),
  evidence('verifications', 'Verification Results', ['id', 'load_code', 'passed', 'expected_cartons', 'loaded_cartons', 'loaded_quantity', 'created_at'],
    { related: ['verification-findings'] }),
  evidence('verification-findings', 'Verification Findings', ['code', 'assignment_id', 'detail']),
  evidence('closures', 'Trailer Closure Evidence', ['load_id', 'verification_id', 'seal', 'actor_id', 'created_at']),
  evidence('seals', 'Trailer Seals', ['load_id', 'code', 'created_at', 'correlation_id']),
  evidence('confirmations', 'Shipment Confirmations', ['shipment_id', 'load_id', 'created_at', 'actor_id', 'correlation_id']),
  evidence('confirmation-failures', 'Confirmation Failures', ['shipment_id', 'reason', 'created_at', 'correlation_id']),
  evidence('tracking-history', 'Shipment Tracking', ['shipment_id', 'event_code', 'notes', 'created_at', 'correlation_id']),
  evidence('departures', 'Gate Departures', ['load_code', 'trailer_code', 'gate_code', 'route_code', 'departed_at', 'correlation_id']),
  evidence('policies', 'Shipping Policy', ['revision', 'allow_partial', 'require_seal', 'require_manifest'], {
    create: action('Set shipping policy', configure, 'policies', policyFields, { method: 'PUT' }),
    actions: [action('Edit shipping policy', configure, 'policies', policyFields, { method: 'PUT', match: 'revision' })],
  }),
]
