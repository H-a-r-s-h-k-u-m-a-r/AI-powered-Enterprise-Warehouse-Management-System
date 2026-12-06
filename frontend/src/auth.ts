import Keycloak from 'keycloak-js'

const config = import.meta.env
export const oidc = new Keycloak({
  url: config.VITE_WAREHOUSE_OIDC_URL === 'same-origin'
    ? window.location.origin
    : config.VITE_WAREHOUSE_OIDC_URL || 'http://127.0.0.1:8180',
  realm: config.VITE_WAREHOUSE_OIDC_REALM || 'warehouseos',
  clientId: config.VITE_WAREHOUSE_OIDC_CLIENT || 'warehouseos-web',
})

let initialization: Promise<boolean> | undefined

export function initializeLogin() {
  initialization ??= oidc.init({ onLoad: 'check-sso', pkceMethod: 'S256', checkLoginIframe: false })
  return initialization
}

export async function tokenForRequest() {
  try {
    await oidc.updateToken(20)
  } catch {
    oidc.clearToken()
    throw new Error('Your session expired. Sign in again.')
  }
  if (!oidc.token) throw new Error('Sign in to continue.')
  return oidc.token
}

export function signIn() {
  return oidc.login({ redirectUri: window.location.origin + '/login' })
}

export function signOut() {
  return oidc.logout({ redirectUri: window.location.origin + '/login' })
}

export type Grant = {
  permission: string
  tenantId: string | null
  companyId: string | null
  warehouseId: string | null
}

export type Session = { id: string; displayName: string; grants: Grant[]; testDatabase: boolean }

export function hasPermission(session: Session, permission: string) {
  return session.grants.some(grant => grant.permission === permission)
}

export function permits(session: Session, permission: string, tenantId?: string, warehouseId?: string) {
  return session.grants.some(grant => grant.permission === permission
    && (grant.tenantId === null || grant.tenantId === tenantId
      && (grant.warehouseId === null || grant.warehouseId === warehouseId)))
}
