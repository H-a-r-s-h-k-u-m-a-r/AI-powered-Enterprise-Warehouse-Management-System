import type { Action, Field, View } from './inboundViews'

const field = (name: string, label: string, type?: Field['type'], options: Partial<Field> = {}): Field => ({ name, label, type, ...options })
const lookup = (name: string, label: string, reference: string, optional = false): Field => ({ name, label, reference, optional })
const choices = (name: string, label: string, ...values: string[]): Field => ({ name, label, choices: values, initial: values[0] })
const action = (label: string, permission: string, route: string, fields: Field[], options: Partial<Action> = {}): Action =>
  ({ label, permission, route, fields, ...options })
const page = (area: string, path: string, title: string, columns: string[], options: Partial<View> = {}): View =>
  ({ path, title, permission: area + '.read', navigationId: area.toUpperCase() + '_' + path.replaceAll('-', '_').toUpperCase(),
    columns, detail: true, primary: true, ...options })
const child = (area: string, path: string, title: string, columns: string[], options: Partial<View> = {}): View =>
  page(area, path, title, columns, { primary: false, ...options })

const confirmed = [field('reason', 'Operational reason', 'textArea'), field('confirmed', 'Confirm this operation', 'flag')]
const statusExecution = ['QUEUED', 'RUNNING', 'CANCEL_REQUESTED', 'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'STALE', 'CANCELLED', 'MISFIRED']
const jobAdmin = 'console.job.manage'
const clockFields = [field('from', 'From', 'time'), field('through', 'Before', 'time')]
const correlation = field('correlationId', 'Correlation ID')
const scheduleFields = [lookup('jobId', 'Job', 'jobs'), choices('kind', 'Schedule type', 'CRON', 'INTERVAL', 'ONCE'),
  field('cron', 'Cron expression', undefined, { optional: true, rowKey: 'cron_expression' }),
  field('intervalSeconds', 'Interval seconds', 'quantity', { optional: true }), field('firstAt', 'First occurrence', 'time'),
  field('timeZone', 'Warehouse IANA time zone'), choices('misfire', 'Missed occurrences', 'SKIP', 'FIRE_ONCE'),
  field('enabled', 'Enabled', 'flag', { initial: true })]
const jobs = ['code', 'handler', 'group_name', 'host_code', 'enabled', 'held', 'priority', 'timeout_seconds']
const executions = ['job_code', 'status', 'scheduled_at', 'started_at', 'completed_at', 'host_id', 'result_code', 'result_count', 'correlation_id']
const messageStatuses = ['RECEIVED', 'PROCESSING', 'PROCESSED', 'RETRY_WAIT', 'FAILED', 'DEAD_LETTER']
const deliveryStatuses = ['QUEUED', 'DELIVERING', 'DELIVERED', 'ACKNOWLEDGED', 'RETRY_WAIT', 'DEAD_LETTER']

export const consoleViews: View[] = [
  page('console', 'dashboard', 'Console Dashboard', ['status', 'execution_count'],
    { detail: false, related: ['diagnostics', 'health-results', 'alerts'] }),
  page('console', 'jobs', 'Job Definitions', jobs, {
    related: ['schedules', 'dependencies', 'executions'],
    create: action('Create job', jobAdmin, 'jobs', [
      field('code', 'Job code'), lookup('handler', 'Installed handler', 'handler-types'),
      lookup('groupId', 'Job group', 'groups', true), lookup('hostId', 'Assigned host', 'hosts', true),
      field('parameters', 'Job parameters (JSON)', 'json', { initial: '{}' }), field('priority', 'Priority', 'quantity', { initial: '100' }),
      field('timeoutSeconds', 'Timeout seconds', 'quantity', { initial: '60' }),
      field('graceSeconds', 'Grace seconds', 'quantity', { initial: '60' }),
      field('maxAttempts', 'Maximum attempts', 'quantity', { initial: '2' }),
    ], { match: false }),
    actions: [
      action('Run job now', 'console.job.run', 'jobs/{id}/run', confirmed, { idempotent: true, requires: { held: false } }),
      action('Hold job', 'console.job.hold', 'jobs/{id}/hold', confirmed, { requires: { held: false } }),
      action('Resume job', 'console.job.hold', 'jobs/{id}/resume', confirmed, { requires: { held: true } }),
      action('Disable future schedules', jobAdmin, 'jobs/{id}/disable', confirmed, { requires: { enabled: true } }),
      action('Enable future schedules', jobAdmin, 'jobs/{id}/enable', confirmed, { requires: { enabled: false } }),
    ],
  }),
  page('console', 'schedules', 'Job Schedules', ['job_code', 'kind', 'time_zone', 'first_at', 'next_at', 'misfire', 'enabled'], {
    create: action('Create job schedule', jobAdmin, 'schedules', scheduleFields, { match: false }),
    actions: [action('Edit job schedule', jobAdmin, 'schedules/{id}', scheduleFields, { method: 'PUT' })],
  }),
  page('console', 'executions', 'Job Execution Monitor', executions, {
    filters: statusExecution, requestFilters: [correlation, ...clockFields], related: ['attempts', 'logs'],
    actions: [
      action('Retry execution', 'console.job.recover', 'executions/{id}/retry', confirmed,
        { states: ['FAILED', 'TIMED_OUT', 'STALE', 'MISFIRED'] }),
      action('Cancel execution', 'console.job.recover', 'executions/{id}/cancel', confirmed, { states: ['QUEUED', 'RUNNING'] }),
    ],
  }),
  page('console', 'groups', 'Job Groups', ['code', 'name', 'created_at'], {
    related: ['jobs'],
    create: action('Create job group', jobAdmin, 'groups', [field('code', 'Group code'), field('name', 'Group name')], { match: false }),
  }),
  page('console', 'dependencies', 'Job Dependencies', ['job_code', 'prerequisite_code', 'active'], {
    create: action('Add job dependency', jobAdmin, 'dependencies', [
      lookup('jobId', 'Dependent job', 'jobs'), lookup('prerequisiteId', 'Prerequisite job', 'jobs'),
    ], { match: false }),
    actions: [action('Deactivate dependency', jobAdmin, 'dependencies/{id}/deactivate', confirmed, { requires: { active: true } })],
  }),
  page('console', 'hosts', 'Host Management', ['code', 'environment', 'application', 'capabilities', 'status', 'heartbeat_at', 'active_jobs'], {
    filters: ['ONLINE', 'STALE', 'OFFLINE'],
    create: action('Register execution host', 'console.host.manage', 'hosts', [
      field('code', 'Host code'), field('environment', 'Environment'), field('application', 'Application'),
      field('capabilities', 'Installed handler codes', 'codes'),
    ], { match: false }),
    actions: [
      action('Enable host', 'console.host.manage', 'hosts/{id}/enable', confirmed, { requires: { enabled: false } }),
      action('Disable host', 'console.host.manage', 'hosts/{id}/disable', confirmed, { requires: { enabled: true } }),
    ],
  }),
  page('console', 'maintenance', 'Maintenance Windows', ['group_id', 'starts_at', 'ends_at', 'reason', 'active'], {
    create: action('Add maintenance window', jobAdmin, 'maintenance', [
      lookup('groupId', 'Restrict to job group', 'groups', true), field('startsAt', 'Starts at', 'time'),
      field('endsAt', 'Ends at', 'time'), field('reason', 'Reason', 'textArea'),
    ], { match: false }),
    actions: [action('End maintenance window', jobAdmin, 'maintenance/{id}/deactivate', confirmed, { requires: { active: true } })],
  }),
  page('console', 'alerts', 'Action Portal', ['severity', 'code', 'reference_type', 'reference_id', 'status', 'owner_id',
    'occurrence_count', 'last_seen_at', 'correlation_id'], {
    filters: ['OPEN', 'ACKNOWLEDGED', 'RESOLVED'], requestFilters: [correlation], related: ['alert-history', 'diagnostics'],
    actions: [
      action('Acknowledge alert', 'console.alert.manage', 'alerts/{id}/acknowledge', confirmed, { states: ['OPEN'] }),
      action('Resolve alert', 'console.alert.manage', 'alerts/{id}/resolve', confirmed, { states: ['OPEN', 'ACKNOWLEDGED'] }),
    ],
  }),
  page('console', 'health-results', 'Health Check Dashboard', ['check_code', 'status', 'measured_value', 'unit', 'observed_at', 'correlation_id'], {
    permission: 'console.health.read', filters: ['PASS', 'FAIL', 'UNKNOWN'], related: ['health-checks', 'diagnostics'],
  }),
  page('console', 'logs', 'Log Explorer', ['created_at', 'service', 'severity', 'code', 'measured_count', 'execution_id', 'message_id', 'correlation_id'], {
    filters: ['INFO', 'WARNING', 'ERROR'], requestFilters: [field('service', 'Service'), field('executionId', 'Execution ID', 'quantity'),
      field('transactionId', 'Transaction ID', 'quantity'), correlation, ...clockFields], related: ['archived-logs'],
  }),
  child('console', 'archived-logs', 'Archived Operational Logs', ['created_at', 'archived_at', 'service', 'severity', 'code', 'correlation_id'],
    { filters: ['INFO', 'WARNING', 'ERROR'], requestFilters: [correlation, ...clockFields] }),
  child('console', 'attempts', 'Execution Attempts', ['execution_id', 'attempt_number', 'host_id', 'status', 'result_code', 'started_at', 'finished_at']),
  child('console', 'health-checks', 'Health Check Definitions', ['check_code', 'threshold_value', 'enabled', 'version'], {
    actions: [action('Configure health check', jobAdmin, 'health-checks', [
      field('code', 'Check code', undefined, { rowKey: 'check_code' }),
      field('threshold', 'Threshold', 'quantity', { rowKey: 'threshold_value', optional: true }),
      field('enabled', 'Enabled', 'flag'),
    ], { method: 'PUT' })],
  }),
  child('console', 'alert-history', 'Alert History', ['alert_id', 'action', 'actor_id', 'reason', 'created_at', 'correlation_id']),
  child('console', 'diagnostics', 'Console Diagnostics', ['code', 'reference_type', 'reference_id', 'severity', 'observed_at', 'correlation_id'],
    { permission: 'console.health.read' }),
]

const configure = 'integration.configure'
const replay = 'integration.replay'
const configurationActions = (path: string, noun: string, field = 'enabled'): Action[] => [
  action('Enable ' + noun, configure, path + '/{id}/enable', confirmed, { requires: { [field]: false } }),
  action('Disable ' + noun, configure, path + '/{id}/disable', confirmed, { requires: { [field]: true } }),
]
const inboundFields = ['external_id', 'source', 'interface_code', 'transaction_type', 'status', 'attempt_count', 'error_code', 'created_at', 'correlation_id']
const deliveryFields = ['event_id', 'destination', 'interface_code', 'event_type', 'status', 'attempt_count', 'last_error_code', 'confirmed_at', 'correlation_id']
const transactionFilters = [lookup('interfaceId', 'Interface', 'interfaces'), lookup('systemId', 'Source or destination', 'systems'),
  field('type', 'Transaction or event type'), correlation, ...clockFields]
const inboundRecovery = action('Replay inbound transaction', replay, 'inbound/{id}/replay', confirmed, { states: ['PROCESSED', 'FAILED', 'RETRY_WAIT'] })
const outboundRecovery = action('Replay delivery', replay, 'deliveries/{id}/replay', confirmed, { states: ['DELIVERED', 'ACKNOWLEDGED', 'RETRY_WAIT'] })
const mailboxLinks = ['inbound-attempts', 'payloads', 'transformed-payloads', 'replays']
const approvalFields = [lookup('systemId', 'External system', 'systems'), field('code', 'Interface code'),
  choices('direction', 'Direction', 'INBOUND', 'OUTBOUND'),
  choices('transactionType', 'Transaction type', 'ITEM', 'PURCHASE_ORDER', 'ASN', 'OUTBOUND_ORDER', 'ORDER_CANCELLATION', 'INVENTORY_SNAPSHOT', 'BUSINESS_EVENT'),
  choices('transport', 'Transport', 'REST_JSON', 'CSV', 'WEBHOOK', 'HTTP'),
  field('schemaVersion', 'Payload schema version', 'quantity', { initial: '1' }),
  lookup('mappingId', 'Mapping revision', 'transformations', true), lookup('endpointId', 'Approved endpoint', 'endpoints', true),
  choices('acknowledgement', 'Acknowledgement', 'HTTP_OK', 'EVENT_ID'),
  field('timeoutSeconds', 'Timeout seconds', 'quantity', { initial: '10' }),
  field('maxAttempts', 'Maximum attempts', 'quantity', { initial: '3' }),
  field('initialRetrySeconds', 'Initial retry seconds', 'quantity', { initial: '5' })]

export const integrationViews: View[] = [
  page('integration', 'dashboard', 'Integration Dashboard', ['direction', 'status', 'record_count'],
    { detail: false, related: ['diagnostics', 'outbox', 'subscriptions'] }),
  page('integration', 'systems', 'External Systems', ['code', 'name', 'identity_id', 'enabled'], {
    related: ['interfaces', 'endpoints', 'service-accounts'],
    creates: [
      action('Register external system', configure, 'systems', [field('code', 'System code'), field('name', 'System name'),
        lookup('identityId', 'Bound service account', 'service-accounts', true)], { match: false }),
      action('Bind Keycloak service identity', 'iam.manage', 'service-accounts', [
        field('subject', 'Keycloak service subject'), field('clientId', 'OIDC client ID'), field('displayName', 'Display name'),
      ], { match: false }),
    ],
    actions: configurationActions('systems', 'system'),
  }),
  page('integration', 'interfaces', 'Interface Definitions', ['code', 'direction', 'transaction_type', 'transport', 'schema_version', 'revision', 'active'], {
    related: ['transformations', 'endpoints', 'subscriptions'],
    create: action('Publish interface', configure, 'interfaces', approvalFields, { method: 'PUT' }),
    actions: [action('Publish interface revision', configure, 'interfaces', approvalFields,
      { method: 'PUT', match: 'revision', requires: { active: true } })],
  }),
  page('integration', 'inbound', 'Inbound Transactions', inboundFields,
    { filters: messageStatuses, requestFilters: transactionFilters, actions: [inboundRecovery], related: ['transaction-details', ...mailboxLinks] }),
  page('integration', 'deliveries', 'Outbound Transactions', deliveryFields, {
    filters: deliveryStatuses, requestFilters: transactionFilters, actions: [outboundRecovery], related: ['delivery-attempts', 'acknowledgements', 'replays'],
  }),
  page('integration', 'transaction-details', 'Transaction Details', inboundFields,
    { parent: 'inbound', requestFilters: transactionFilters, actions: [inboundRecovery], related: mailboxLinks }),
  page('integration', 'payloads', 'Payload Viewer', ['external_id', 'content_type', 'created_at', 'correlation_id'],
    { permission: 'integration.payload', related: ['transformed-payloads'] }),
  page('integration', 'transformations', 'Transformation Details', ['code', 'revision', 'created_at', 'correlation_id'], {
    create: action('Create transformation', configure, 'transformations', [field('code', 'Mapping code'),
      field('aliases', 'Top-level aliases (JSON)', 'json', { initial: '{}' })], { method: 'PUT' }),
    actions: [action('Publish mapping revision', configure, 'transformations', [field('code', 'Mapping code'),
      field('aliases', 'Top-level aliases (JSON)', 'json')], { method: 'PUT', match: 'revision' })],
  }),
  page('integration', 'failed', 'Failed Transactions', inboundFields, {
    parent: 'inbound', query: { status: 'DEAD_LETTER' }, actions: [action('Recover failed transaction', 'integration.dead_letter',
      'inbound/{id}/replay', confirmed, { states: ['DEAD_LETTER'], additionalPermission: replay })], related: ['dead-letter', 'inbound-attempts'],
  }),
  page('integration', 'retry-queue', 'Retry Queue', deliveryFields,
    { parent: 'deliveries', query: { status: 'RETRY_WAIT' }, actions: [outboundRecovery], related: ['inbound-retries'] }),
  page('integration', 'dead-letter', 'Dead-Letter Queue', deliveryFields, {
    parent: 'deliveries', query: { status: 'DEAD_LETTER' }, related: ['failed', 'delivery-attempts'],
    actions: [action('Recover dead-letter delivery', 'integration.dead_letter', 'deliveries/{id}/replay', confirmed,
      { states: ['DEAD_LETTER'], additionalPermission: replay })],
  }),
  page('integration', 'replays', 'Replay History', ['message_id', 'delivery_id', 'reason', 'actor_id', 'created_at', 'correlation_id'],
    { requestFilters: [correlation] }),
  page('integration', 'outbox', 'Outbox Monitor', ['id', 'event_type', 'aggregate_type', 'aggregate_id', 'destinations', 'created_at', 'correlation_id'],
    { requestFilters: [field('type', 'Event type'), correlation], related: ['deliveries', 'subscriptions', 'checkpoints', 'diagnostics'] }),
  child('integration', 'inbound-retries', 'Inbound Retry Queue', inboundFields,
    { parent: 'inbound', query: { status: 'RETRY_WAIT' }, actions: [inboundRecovery] }),
  child('integration', 'service-accounts', 'Bound Service Accounts', ['code', 'name', 'user_id', 'enabled', 'created_at'],
    { permission: configure }),
  child('integration', 'endpoints', 'Approved Endpoints', ['code', 'system_id', 'transport', 'destination_ref', 'secret_ref', 'enabled'], {
    create: action('Register approved HTTP endpoint', configure, 'endpoints', [field('code', 'Endpoint code'), lookup('systemId', 'External system', 'systems'),
      field('destinationRef', 'Destination reference'), field('secretRef', 'Secret reference', undefined, { optional: true })], { match: false }),
    actions: configurationActions('endpoints', 'endpoint'),
  }),
  child('integration', 'subscriptions', 'Event Subscriptions', ['interface_id', 'event_type', 'after_event_id', 'active'], {
    create: action('Subscribe to outbox events', configure, 'subscriptions', [lookup('interfaceId', 'Outbound interface', 'interfaces'),
      choices('eventType', 'Event type', 'receipt.completed', 'inventory.adjusted', 'inventory.reconciliation.completed', 'order.partially.shipped',
        'order.shipped', 'shipment.confirmed', 'trailer.dispatched'), field('afterEventId', 'Start after event ID', 'quantity', { initial: '0' })],
      { match: false }),
    actions: configurationActions('subscriptions', 'subscription', 'active'),
  }),
  child('integration', 'checkpoints', 'Delivery Checkpoints', ['id', 'last_confirmed_event_id', 'confirmed_at']),
  child('integration', 'inbound-attempts', 'Inbound Attempts', ['message_id', 'attempt_number', 'status', 'error_code', 'business_kind',
    'business_id', 'business_correlation_id', 'finished_at'], { related: ['message-details', 'transformed-payloads'] }),
  child('integration', 'message-details', 'Validation Details', ['attempt_id', 'row_number', 'code', 'field_name', 'business_id']),
  child('integration', 'transformed-payloads', 'Transformed Payloads', ['message_id', 'attempt_number', 'correlation_id'],
    { permission: 'integration.payload' }),
  child('integration', 'delivery-attempts', 'Delivery Attempts', ['delivery_id', 'attempt_number', 'status', 'http_status',
    'response_size', 'error_code', 'correlation_id'], { related: ['acknowledgements'] }),
  child('integration', 'acknowledgements', 'External Acknowledgements', ['attempt_id', 'external_event_id', 'acknowledged_at']),
  child('integration', 'diagnostics', 'Integration Diagnostics', ['code', 'reference_type', 'reference_id', 'severity', 'observed_at', 'correlation_id'],
    { permission: 'integration.diagnostics' }),
]
