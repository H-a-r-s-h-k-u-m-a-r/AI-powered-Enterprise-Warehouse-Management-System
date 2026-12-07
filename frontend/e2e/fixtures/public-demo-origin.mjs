const label = '[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?'
const freeNgrokOrigin = new RegExp(`^https://${label}\\.ngrok-free\\.(?:app|dev)$`)
const quickTunnelOrigin = new RegExp(`^https://${label}\\.trycloudflare\\.com$`)

export function isNgrokDemoOrigin(origin) {
  return freeNgrokOrigin.test(origin ?? '')
}

export function isPublicDemoOrigin(origin) {
  return isNgrokDemoOrigin(origin) || quickTunnelOrigin.test(origin ?? '')
}
