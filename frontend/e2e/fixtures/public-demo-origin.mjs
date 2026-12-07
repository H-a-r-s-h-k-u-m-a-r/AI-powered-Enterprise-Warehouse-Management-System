import { isIPv4 } from 'node:net'

const label = '[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?'
const freeNgrokOrigin = new RegExp(`^https://${label}\\.ngrok-free\\.(?:app|dev)$`)
const quickTunnelOrigin = new RegExp(`^https://${label}\\.trycloudflare\\.com$`)

export function isNgrokDemoOrigin(origin) {
  return freeNgrokOrigin.test(origin ?? '')
}

export function isPublicDemoOrigin(origin) {
  return isNgrokDemoOrigin(origin) || quickTunnelOrigin.test(origin ?? '')
}

export function ngrokBrowserArgs(origin, address) {
  if (!isNgrokDemoOrigin(origin) || !address) return []
  if (!isIPv4(address)) throw new Error('Expected a verified IPv4 address for the ngrok browser test.')
  return [`--host-resolver-rules=MAP ${new URL(origin).hostname} ${address}`]
}
