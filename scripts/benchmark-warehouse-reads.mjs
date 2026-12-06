// Run after the synthetic receiving-to-dispatch browser fixture and before its cleanup.
const origin = new URL(process.env.WAREHOUSE_BENCHMARK_ORIGIN ?? '')
if (origin.protocol !== 'http:' || origin.hostname !== '127.0.0.1' || !origin.port || origin.pathname !== '/'
    || origin.username || origin.password || origin.search || origin.hash) throw new Error('Use the isolated loopback frontend origin.')
const token = process.env.WAREHOUSE_TEST_ADMIN_TOKEN
if (!token) throw new Error('Supply the dedicated signed verification identity in the process environment.')

async function get(path) {
  const response = await fetch(new URL(path, origin), {
    headers: { Authorization: 'Bearer ' + token }, redirect: 'error', signal: AbortSignal.timeout(8000),
  })
  if (!response.ok) {
    await response.body?.cancel()
    throw new Error(`HTTP ${response.status}`)
  }
  return response.json()
}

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
const before = await contention()
const contentionSamples = []
let samplingErrors = 0
let inFlight = null
const sampler = setInterval(() => {
  if (inFlight) return
  inFlight = contention().then(sample => contentionSamples.push(sample))
    .catch(() => { samplingErrors++ })
    .finally(() => { inFlight = null })
}, 500)
const started = performance.now()
try {
  await Promise.all(Array.from({ length: concurrency }, worker))
} finally {
  clearInterval(sampler)
}
const elapsed = performance.now() - started
await inFlight
const after = await contention()
function maximum(field) {
  const values = contentionSamples.map(sample => sample[field]).filter(Number.isFinite)
  return values.length ? Math.max(...values) : null
}

function summary(times) {
  const sorted = [...times].sort((left, right) => left - right)
  const midpoint = Math.floor(sorted.length / 2)
  const median = sorted.length % 2 ? sorted[midpoint] : (sorted[midpoint - 1] + sorted[midpoint]) / 2
  const percentile = rank => Number(sorted[Math.ceil(sorted.length * rank) - 1].toFixed(2))
  return { samples: times.length, medianMs: Number(median.toFixed(2)), p95Ms: percentile(0.95) }
}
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
  contentionBefore: before, contentionDuring: { samples: contentionSamples.length, errors: samplingErrors,
    databaseTimeouts: contentionSamples.filter(sample => sample.databaseStatus === 'TIMED_OUT').length,
    maxVisibleLockWaits: maximum('visibleLockWaits'), maxPoolPending: maximum('poolPending') }, contentionAfter: after,
  operations: operations.map(operation => ({ name: operation.name, ...summary(operation.times), errors: operation.errors })),
  engine,
}, null, 2))
if (errors || engine?.errors) process.exitCode = 1
