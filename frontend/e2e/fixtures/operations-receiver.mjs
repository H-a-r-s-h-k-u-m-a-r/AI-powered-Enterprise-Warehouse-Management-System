import { createServer } from 'node:http'
import { writeFile } from 'node:fs/promises'

const readyFile = process.argv[2]
if (!readyFile) throw new Error('Provide a local readiness file for the test receiver.')
const receipts = new Set()
const server = createServer(async (request, response) => {
  if (request.method !== 'POST' || request.url !== '/warehouse-events') return response.writeHead(404).end()
  const id = request.headers['x-warehouseos-event-id']
  if (typeof id !== 'string' || id !== request.headers['idempotency-key']) return response.writeHead(400).end()
  let bytes = 0
  const parts = []
  try {
    for await (const chunk of request) {
      bytes += chunk.length
      if (bytes > 524288) return response.writeHead(413).end()
      parts.push(chunk)
    }
    const event = JSON.parse(Buffer.concat(parts).toString('utf8'))
    if (event.id !== id || event.schema_version !== 1) return response.writeHead(400).end()
    receipts.add(id)
    response.writeHead(204, {
      'X-WarehouseOS-Acknowledgement': id,
      'Cache-Control': 'no-store',
    }).end()
  } catch {
    response.writeHead(400).end()
  }
})
await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve) })
await writeFile(readyFile, JSON.stringify({ port: server.address().port, pid: process.pid }), { flag: 'wx' })
