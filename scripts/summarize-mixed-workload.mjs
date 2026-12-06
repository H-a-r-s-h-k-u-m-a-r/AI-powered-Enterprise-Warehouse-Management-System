import { readFile } from 'node:fs/promises'

const [, , log, expected = '3'] = process.argv
if (!log || !/^[1-3]$/.test(expected)) throw new Error('Provide a local mixed-workload log and a run count from one to three.')

const marker = 'Synthetic mixed workload '
const lines = (await readFile(log, 'utf8')).replace(/^\uFEFF/, '').split(/\r?\n/)
const runs = lines.filter(line => line.startsWith(marker)).map(line => JSON.parse(line.slice(marker.length)))
if (runs.length !== Number(expected)) throw new Error(`Expected ${expected} complete windows and found ${runs.length}.`)

function summarize(samples) {
  const latencies = samples.map(({ milliseconds }) => milliseconds).sort((left, right) => left - right)
  const count = latencies.length
  const mid = Math.floor(count / 2)
  const errors = samples.filter(({ status }) => status < 200 || status > 299).length
  if (!count) return { samples: 0, errors: 0 }
  const percentile = fraction => latencies[Math.ceil(count * fraction) - 1]
  return { samples: count, errors, errorRatePercent: Number((100 * errors / count).toFixed(2)),
    medianMs: Number((count % 2 ? latencies[mid] : (latencies[mid - 1] + latencies[mid]) / 2).toFixed(2)),
    ...(count >= 20 ? { p95Ms: percentile(0.95) } : {}), ...(count >= 200 ? { p99Ms: percentile(0.99) } : {}) }
}

const expectedWrites = [
  'inventory reserve', 'inventory release', 'outbound eligibility', 'wave allocation preview', 'wave release and reservations',
  'task queue claim', 'task execution start', 'pick confirmation', 'pack contents', 'seal carton', 'staging assignment',
  'staging confirmation', 'shipment confirmation', 'scheduler enqueue', 'integration subscription',
]
for (const run of runs) {
  if (!Number.isFinite(run.milliseconds) || run.milliseconds <= 0 || run.readClients !== 2
      || expectedWrites.some(name => !run.writes.some(write => write.name === name))) {
    throw new Error('A completed window has missing timing, concurrency, or business operation samples.')
  }
}
const reads = runs.flatMap(run => run.samples.map(([name, status, milliseconds]) => ({ name, status, milliseconds })))
const writes = runs.flatMap(run => run.writes)
const milliseconds = runs.reduce((sum, run) => sum + run.milliseconds, 0)
const observations = runs.flatMap(run => run.contention)
const sampleErrors = runs.reduce((sum, run) => sum + run.samplingErrors, 0)
function max(field) {
  const values = observations.map(result => result[field]).filter(Number.isFinite)
  return values.length ? Math.max(...values) : null
}
function byOperation(samples) {
  const groups = new Map()
  for (const sample of samples) {
    const group = groups.get(sample.name) ?? []
    group.push(sample)
    groups.set(sample.name, group)
  }
  return [...groups].map(([name, group]) => ({ name, ...summarize(group) }))
}
const categories = {
  all: summarize([...reads, ...writes]),
  read: summarize(reads),
  write: summarize(writes),
}
const report = { completedWindows: runs.length, readClients: 2, writeClients: 1,
  elapsedSeconds: Number((milliseconds / 1000).toFixed(2)),
  requestsPerSecond: Number((1000 * (categories.all.samples - categories.all.errors) / milliseconds).toFixed(2)),
  ...categories,
  contention: { samples: observations.length, sampleErrors,
    timedOut: observations.filter(result => result.databaseStatus === 'TIMED_OUT').length,
    maxLockWaits: max('lockWaits'), maxPoolPending: max('poolPending') },
  readsByOperation: byOperation(reads), writesByOperation: byOperation(writes),
}
console.log(JSON.stringify(report, null, 2))
if (report.all.errors || sampleErrors) process.exitCode = 1
