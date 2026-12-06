// Run after the synthetic receiving-to-dispatch browser fixture and before its cleanup.
const origin = new URL(process.env.WAREHOUSE_BENCHMARK_ORIGIN ?? '')
if (origin.protocol !== 'http:' || origin.hostname !== '127.0.0.1' || !origin.port || origin.pathname !== '/'
    || origin.username || origin.password || origin.search || origin.hash) throw new Error('Use the isolated loopback frontend origin.')
const token = process.env.WAREHOUSE_TEST_ADMIN_TOKEN
if (!token) throw new Error('Supply the dedicated signed verification identity in the process environment.')

async function api(path, { method = 'GET', body, headers } = {}) {
  const response = await fetch(new URL(path, origin), {
    method, body: body === undefined ? undefined : JSON.stringify(body),
    headers: { Authorization: 'Bearer ' + token, ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...headers },
    redirect: 'error', signal: AbortSignal.timeout(8000),
  })
  if (!response.ok) {
    await response.body?.cancel()
    throw new Error(`${method} ${path.split('?')[0]} returned HTTP ${response.status}`)
  }
  return response.json()
}

const get = api

if ((await get('/api/v1/me')).testDatabase !== true) throw new Error('The API is not connected to warehouse_os_test.')
const matching = []
for (let page = 0; page < 10; page++) {
  const result = await get('/api/v1/me/warehouses?size=100&page=' + page)
  matching.push(...result.items.filter(item => item.tenantName === 'Inbound verification tenant'
    && item.code === 'WH' && item.name === 'Verification warehouse'))
  if ((page + 1) * result.size >= result.totalElements) break
}
if (matching.length !== 1) throw new Error('Expected one cleanly isolated receiving-to-dispatch fixture.')
const { tenantId, id } = matching[0]
if (![tenantId, id].every(value => /^[1-9][0-9]{0,18}$/.test(value))) throw new Error('Invalid fixture scope.')
const tenant = await get('/api/v1/tenants/' + tenantId)
if (!/^IN_E2E_[A-F0-9]{8}$/.test(tenant.code)) throw new Error('The fixture tenant does not have the verification marker.')
const scope = `/tenants/${tenantId}/warehouses/${id}/`
const operations = [
  ['Inventory reservations', 'inventory' + scope + 'reservations'],
  ['Outbound eligibility history', 'outbound' + scope + 'eligibility-history'],
  ['Wave allocations', 'waves' + scope + 'allocations'],
  ['Execution task queue', 'execution' + scope + 'tasks'],
  ['Shipment confirmations', 'shipping' + scope + 'confirmations'],
  ['Scheduler executions', 'console' + scope + 'executions'],
  ['Integration deliveries', 'integration' + scope + 'deliveries'],
].map(([name, path]) => ({ name, path: '/api/v1/' + path + '?size=10', times: [], errors: 0 }))

for (const operation of operations) {
  const result = await get(operation.path)
  if (!result.items?.length) throw new Error(`The fixture has no records for ${operation.name}.`)
}

async function contention() {
  const snapshot = await get('/api/v1/operations/instance/summary')
  return { databaseStatus: snapshot.database_status, visibleLockWaits: snapshot.visible_lock_waits ?? null,
    poolPending: snapshot.pool_pending ?? null }
}

const concurrency = 2
const rounds = 30
let next = 0
async function worker() {
  while (next < operations.length * rounds) {
    const operation = operations[next++ % operations.length]
    const start = performance.now()
    try { await get(operation.path) } catch { operation.errors++ }
    operation.times.push(performance.now() - start)
  }
}
async function measure(work) {
  const before = await contention()
  const samples = []
  let errors = 0
  let inFlight = null
  const sampler = setInterval(() => {
    if (inFlight) return
    inFlight = contention().then(sample => samples.push(sample))
      .catch(() => { errors++ })
      .finally(() => { inFlight = null })
  }, 500)
  const start = performance.now()
  try { await work() } finally { clearInterval(sampler) }
  const elapsed = performance.now() - start
  await inFlight
  const after = await contention()
  function maximum(field) {
    const values = samples.map(sample => sample[field]).filter(Number.isFinite)
    return values.length ? Math.max(...values) : null
  }
  return { elapsed, contentionBefore: before, contentionAfter: after, contentionDuring: { samples: samples.length, errors,
    databaseTimeouts: samples.filter(sample => sample.databaseStatus === 'TIMED_OUT').length,
    maxVisibleLockWaits: maximum('visibleLockWaits'), maxPoolPending: maximum('poolPending') } }
}

function summary(times) {
  const sorted = [...times].sort((left, right) => left - right)
  const midpoint = Math.floor(sorted.length / 2)
  const median = sorted.length % 2 ? sorted[midpoint] : (sorted[midpoint - 1] + sorted[midpoint]) / 2
  const percentile = rank => Number(sorted[Math.ceil(sorted.length * rank) - 1].toFixed(2))
  return { samples: times.length, medianMs: Number(median.toFixed(2)), p95Ms: percentile(0.95),
    ...(times.length >= 200 ? { p99Ms: percentile(0.99) } : {}) }
}
const { elapsed, ...contentionMetrics } = await measure(() => Promise.all(Array.from({ length: concurrency }, worker)))
const times = operations.flatMap(operation => operation.times)
const errors = operations.reduce((sum, operation) => sum + operation.errors, 0)
let engine
if (process.argv.includes('--engine')) {
  const port = Number(process.env.WAREHOUSE_COPILOT_ENGINE_PORT)
  const internalToken = process.env.WAREHOUSE_COPILOT_INTERNAL_TOKEN
  if (!Number.isInteger(port) || port < 1024 || port > 65535 || !internalToken) throw new Error('Set the isolated engine address and token.')
  const parserTimes = []
  let parserErrors = 0
  for (let sample = 0; sample < 30; sample++) {
    const start = performance.now()
    try {
      const response = await fetch(`http://127.0.0.1:${port}/internal/sql/validate`, {
        method: 'POST', headers: { Authorization: 'Bearer ' + internalToken, 'Content-Type': 'application/json' },
        body: JSON.stringify({ sql: 'SELECT id, status FROM diagnostics.job_executions WHERE status = :status LIMIT 10' }),
        redirect: 'error', signal: AbortSignal.timeout(5000),
      })
      const result = await response.json()
      if (!response.ok || result.relation !== 'job_executions') parserErrors++
    } catch { parserErrors++ }
    parserTimes.push(performance.now() - start)
  }
  engine = { operation: 'Local Workbench parse and validation', ...summary(parserTimes), errors: parserErrors }
}
console.log(JSON.stringify({ dataset: 'synthetic acceptance fixture', concurrency, ...summary(times), errors,
  errorRatePercent: Number((errors * 100 / times.length).toFixed(2)), requestsPerSecond: Number((times.length * 1000 / elapsed).toFixed(2)),
  ...contentionMetrics,
  operations: operations.map(operation => ({ name: operation.name, ...summary(operation.times), errors: operation.errors })),
  engine,
}, null, 2))
if (errors || engine?.errors) process.exitCode = 1

if (process.argv.includes('--reservations')) {
  const inventory = '/api/v1/inventory' + scope
  const inbound = '/api/v1/inbound' + scope
  const run = 'PH19-BENCH-' + crypto.randomUUID().toUpperCase()
  const quantity = String(concurrency)
  const creationDate = new Date().toISOString().slice(0, 10)
  function post(path, body, headers) { return api(inbound + path, { method: 'POST', body, headers }) }
  async function find(path, predicate) {
    const result = (await get(inbound + path)).items.find(predicate)
    if (!result) throw new Error(`Expected synthetic fixture record from ${path.split('?')[0]}.`)
    return result
  }
  const supplier = await find('suppliers?q=VENDOR', row => row.code === 'VENDOR')
  const item = await find('items?q=LIVE-SKU', row => row.code === 'LIVE-SKU')
  const receiving = await find('location-profiles', row => row.kind === 'RECEIVING')
  const purchase = await post('purchase-orders', { code: run, supplierId: supplier.id, expectedDate: creationDate,
    lines: [{ itemId: item.id, uom: 'EA', quantity, schedules: [{ date: creationDate, quantity }] }] })
  const line = await find(`purchase-order-lines?q=${purchase.id}`, row => row.purchase_order_id === purchase.id)
  const receipt = await post('receipts', { code: run, poId: purchase.id, receivingLocationId: receiving.location_id })
  const stock = await post(`receipts/${receipt.id}/scan`, { poLineId: line.id, scan: item.code, uom: 'EA', quantity,
    lpnCode: run, lpnKind: 'LOOSE', damaged: false }, { 'Idempotency-Key': crypto.randomUUID() })
  if (stock.disposition === 'QUARANTINE') {
    const inspection = await find(`inspections?q=${receipt.id}`, row => row.receipt_id === receipt.id)
    await post(`inspections/${inspection.id}/resolve`, { outcome: 'PASSED', notes: 'Synthetic benchmark receipt inspection' },
      { 'If-Match': `"${inspection.version}"` })
  }
  const recorded = await find(`receipts?q=${run}`, row => row.id === receipt.id)
  await post(`receipts/${receipt.id}/complete`, undefined, { 'If-Match': `"${recorded.version}"` })
  const plan = await post('putaway-requests', { balanceId: stock.balance_id })
  if (!plan.task_id || !plan.destination_location_id) throw new Error('No eligible storage for the benchmark receipt.')
  const location = await get(inventory + 'stock-locations/' + plan.destination_location_id)
  const startedTask = await post(`putaway-tasks/${plan.task_id}/start`, undefined, { 'If-Match': '"0"' })
  await post(`putaway-tasks/${plan.task_id}/confirm`, { lpn: run, destination: location.code },
    { 'If-Match': `"${startedTask.version}"` })
  const stocked = await get(inventory + 'availability?q=' + encodeURIComponent(run))
  const position = stocked.items.find(row => row.lpn_code === run && Number(row.allocatable_quantity) === concurrency)
  if (!position) throw new Error('The synthetic receipt did not yield the expected available stock.')
  const transactions = inventory + 'transactions?q=' + encodeURIComponent(run) + '&size=1'
  const ledgerBefore = (await get(transactions)).totalElements
  const idPattern = /^[1-9][0-9]{0,18}$/
  if (![position.id, position.item_id].every(value => idPattern.test(value))) throw new Error('Invalid synthetic stock reference.')
  const demandIds = []
  for (let index = 0; index < concurrency; index++) {
    const demand = await api(inventory + 'demands', { method: 'POST', body: {
      itemId: position.item_id, quantity: '1', source: 'INTERNAL', reference: `${run}-${index}`,
    } })
    if (!idPattern.test(demand.id)) throw new Error('Invalid benchmark demand reference.')
    demandIds.push(demand.id)
  }
  const latency = { reserve: [], release: [] }
  const issues = []
  let completed = 0
  async function timed(operation, work) {
    const start = performance.now()
    try { return await work() } finally { latency[operation].push(performance.now() - start) }
  }
  async function reserveAndRelease(demandId) {
    for (let round = 0; round < 100 && issues.length === 0; round++) {
      try {
        const result = await timed('reserve', () => api(inventory + 'reservations', { method: 'POST',
          headers: { 'Idempotency-Key': crypto.randomUUID() }, body: { demandId, balanceId: position.id, quantity: '1',
            allowPartial: false, expiresAt: new Date(Date.now() + 600_000).toISOString() } }))
        if (!idPattern.test(result.id) || !/^[0-9]+$/.test(result.version) || Number(result.reserved_quantity) !== 1) {
          throw new Error('Unexpected reservation response.')
        }
        const closed = await timed('release', () => api(inventory + `reservations/${result.id}/release`, { method: 'POST',
          headers: { 'If-Match': `"${result.version}"` } }))
        if (closed.status !== 'RELEASED') throw new Error('Reservation did not close.')
        completed++
      } catch (error) {
        issues.push(error.message)
      }
    }
  }
  const { elapsed: writeMs, ...writeContention } = await measure(() => Promise.all(demandIds.map(reserveAndRelease)))
  const after = await get(inventory + 'details/' + position.id)
  const active = await get(inventory + 'reservations?status=ACTIVE&q=' + encodeURIComponent(run))
  const released = await get(inventory + 'reservations?status=RELEASED&q=' + encodeURIComponent(run) + '&size=1')
  const ledgerAfter = (await get(transactions)).totalElements
  const conserved = ['quantity', 'held_quantity', 'reserved_quantity', 'allocatable_quantity'].every(field =>
    position[field] != null && position[field] === after[field]) && active.totalElements === 0
    && released.totalElements === completed && ledgerBefore > 0 && ledgerBefore === ledgerAfter
  const attempted = latency.reserve.length + latency.release.length
  console.log(JSON.stringify({ dataset: 'synthetic acceptance fixture', workload: 'two demands against one balance', concurrency,
    completedPairs: completed, attempted, issues, errorRatePercent: Number((100 * issues.length / attempted).toFixed(2)),
    requestsPerSecond: Number((attempted * 1000 / writeMs).toFixed(2)), stockConserved: conserved,
    activeReservationsAfter: active.totalElements, releasedReservations: released.totalElements,
    stockLedgerEntriesBefore: ledgerBefore, stockLedgerEntriesAfter: ledgerAfter,
    reserve: latency.reserve.length && summary(latency.reserve), release: latency.release.length && summary(latency.release),
    ...writeContention,
  }, null, 2))
  if (!conserved || completed !== 200 || issues.length) process.exitCode = 1
}
