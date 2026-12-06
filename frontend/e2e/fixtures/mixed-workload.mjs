import { setTimeout as pause } from 'node:timers/promises'

const intervalMs = 400
const samplingMs = 500
const maxRequestsPerReader = 240
const maxWindowMs = 180_000
const reads = [
  ['Inventory reservations', 'inventory', 'reservations'],
  ['Outbound eligibility', 'outbound', 'eligibility-history'],
  ['Wave allocation', 'waves', 'allocations'],
  ['Picking tasks', 'execution', 'tasks'],
  ['Packing', 'execution', 'cartons'],
  ['Staging', 'execution', 'staging'],
  ['Shipping', 'shipping', 'confirmations'],
  ['Scheduler', 'console', 'executions'],
  ['Integration', 'integration', 'deliveries'],
]

export async function startMixedWorkload(request, origin, tenant, warehouse) {
  const url = new URL(origin)
  if (url.origin !== 'http://127.0.0.1:5174' || ![tenant, warehouse].every(value => /^[1-9][0-9]{0,18}$/.test(value))) {
    throw new Error('Use the isolated frontend origin and valid synthetic scope.')
  }
  const identity = await request.get('/api/v1/me', { timeout: 3000, maxRedirects: 0 })
  const tenantRecord = await request.get('/api/v1/tenants/' + tenant, { timeout: 3000, maxRedirects: 0 })
  try {
    if (!identity.ok() || (await identity.json()).testDatabase !== true || !tenantRecord.ok()
        || !/^IN_E2E_[A-F0-9]{8}$/.test((await tenantRecord.json()).code)) {
      throw new Error('The API or fixture does not match the isolated verification environment.')
    }
  } finally {
    await identity.dispose()
    await tenantRecord.dispose()
  }

  const started = performance.now()
  const samples = []
  const contention = []
  let samplingErrors = 0
  let stopped = false
  const running = () => !stopped && performance.now() - started < maxWindowMs
  const scope = `/tenants/${tenant}/warehouses/${warehouse}/`
  async function reader(offset) {
    for (let count = 0; count < maxRequestsPerReader && running(); count++) {
      const [label, domain, resource] = reads[(count + offset) % reads.length]
      const start = performance.now()
      let status = 0
      try {
        const response = await request.get('/api/v1/' + domain + scope + resource + '?size=10', {
          timeout: 3500, maxRedirects: 0,
        })
        status = response.status()
        await response.dispose()
      } catch { /* A zero status records a failed request without printing transport details. */ }
      samples.push([label, status, Number((performance.now() - start).toFixed(2))])
      if (running()) await pause(intervalMs)
    }
  }
  async function sampleContention() {
    while (running()) {
      try {
        const response = await request.get('/api/v1/operations/instance/summary', { timeout: 3500, maxRedirects: 0 })
        try {
          if (!response.ok()) throw new Error('Sample rejected')
          const state = await response.json()
          contention.push({ lockWaits: state.visible_lock_waits ?? null, poolPending: state.pool_pending ?? null,
            databaseStatus: state.database_status })
        } finally { await response.dispose() }
      } catch { samplingErrors++ }
      if (running()) await pause(samplingMs)
    }
  }
  const tasks = Promise.all([reader(0), reader(4), sampleContention()])
  let end
  return {
    async finish() {
      end ??= performance.now()
      stopped = true
      await tasks
      return { milliseconds: Number((end - started).toFixed(2)), readClients: 2, samples, contention, samplingErrors }
    },
  }
}
