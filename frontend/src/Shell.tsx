import { lazy, Suspense, useEffect, useState } from 'react'
import { Link, Navigate, Route, Routes } from 'react-router-dom'
import { BackendStatus, CatalogWorkspace } from './App'
import { initializeLogin, hasPermission, oidc, permits, signIn, signOut } from './auth'
import type { Session } from './auth'
import { read } from './catalog'
import { AuditScreen, WarehousePicker } from './WorkspacePages'
import { IdentityScreen } from './IdentityScreen'
import { MasterData } from './MasterData'
import { Inbound, OperationsWorkspace } from './Inbound'
import { inventoryViews } from './inventoryViews'
import { Outbound } from './Outbound'
import { outboundViews } from './outboundViews'
import { WaveWorkspace } from './Waves'
import { waveViews } from './waveViews'
import { executionViews } from './executionViews'
import { shippingViews } from './shippingViews'
import { consoleViews, integrationViews } from './operationsViews'
import { Copilot, KnowledgePage } from './Copilot'
import { Brand, Icon } from './Ui'
import { WorkspaceNavigation, type WorkspaceGroup } from './WorkspaceNavigation'
import { Overview } from './Overview'

const Workbench = lazy(() => import('./Workbench').then(module => ({default:module.Workbench})))
const Support = lazy(() => import('./Support').then(module => ({default:module.Support})))
const Recovery = lazy(() => import('./Recovery').then(module => ({default:module.Recovery})))
const Intelligence = lazy(() => import('./Intelligence').then(module => ({default:module.Intelligence})))
const Automation = lazy(() => import('./Automation').then(module => ({default:module.Automation})))
const Administration = lazy(() => import('./Administration').then(module => ({default:module.Administration})))

type LoginState =
  | { status: 'loading' }
  | { status: 'signed-out' }
  | { status: 'error'; message: string }
  | { status: 'signed-in'; session: Session }

function SignInPage() {
  const [failure, setFailure] = useState('')
  return <main className="sign-in">
    <section className="auth-card">
      <span className="feature-icon"><Icon name="lock" size={22} /></span>
      <h1>Sign in to WarehouseOS</h1>
      <p>Use your Keycloak account to open your warehouse workspace.</p>
      <button className="primary" onClick={() => {
        setFailure('')
        void signIn().catch(() => setFailure('Could not open Keycloak sign-in.'))
      }}>Sign in with Keycloak<Icon name="arrow" size={17} /></button>
      {failure && <p className="error-message" role="alert">{failure}</p>}
      <Link className="auth-back" to="/">Back to product overview</Link>
    </section>
  </main>
}

export function Shell() {
  const [state, setState] = useState<LoginState>({ status: 'loading' })
  const [logoutError, setLogoutError] = useState('')
  const [collapsed, setCollapsed] = useState(() => localStorage.getItem('warehouseos.navigation') === 'compact')
  const [mobileOpen, setMobileOpen] = useState(false)

  useEffect(() => {
    const pending = new AbortController()
    oidc.onAuthLogout = () => setState({ status: 'signed-out' })
    async function register() {
      try {
        if (!await initializeLogin()) {
          if (!pending.signal.aborted) setState({ status: 'signed-out' })
          return
        }
        const session = await read<Session>('/api/v1/me', pending.signal)
        if (!pending.signal.aborted) setState({ status: 'signed-in', session })
      } catch (error) {
        if (!pending.signal.aborted && oidc.authenticated) {
          setState({ status: 'error', message: error instanceof Error ? error.message : 'Access could not be verified.' })
        } else if (!pending.signal.aborted) {
          setState(previous => previous.status === 'signed-out' ? previous
            : { status: 'error', message: 'Unable to connect to Keycloak. Check the local identity server.' })
        }
      }
    }
    void register()
    return () => pending.abort()
  }, [])

  function logout() {
    void signOut().catch(() => setLogoutError('Could not sign out from Keycloak. Try again.'))
  }

  const session = state.status === 'signed-in' ? state.session : undefined
  const catalog = session && hasPermission(session, 'catalog.read')
  const iam = session && permits(session, 'iam.manage')
  const audit = session && hasPermission(session, 'audit.read')
  const master = session && session.grants.some(grant => grant.permission.startsWith('master.') && grant.permission.endsWith('.read'))
  const inbound = session && ['inbound.read', 'quality.read', 'inventory.read', 'putaway.read']
    .some(permission => hasPermission(session, permission))
  const inventory = session && inventoryViews.some(view => hasPermission(session, view.permission))
  const outbound = session && outboundViews.some(view => hasPermission(session, view.permission))
  const waves = session && waveViews.some(view => hasPermission(session, view.permission))
  const execution = session && executionViews.some(view => hasPermission(session, view.permission))
  const shipping = session && shippingViews.some(view => hasPermission(session, view.permission))
  const console = session && consoleViews.some(view => hasPermission(session, view.permission))
  const integration = session && integrationViews.some(view => hasPermission(session, view.permission))
  const copilot = session && hasPermission(session, 'ai.copilot.use') && hasPermission(session, 'ai.conversation.manage')
  const knowledge = session && hasPermission(session, 'ai.knowledge.read')
  const workbench = session && hasPermission(session, 'ai.sql.read')
  const support = session && hasPermission(session, 'support.read')
  const recovery = support && hasPermission(session, 'recovery.read')
  const intelligence = session && hasPermission(session, 'prediction.read')
  const automation = session && hasPermission(session, 'automation.read')
  const administration = session && (hasPermission(session, 'administration.config.read') || permits(session, 'operations.instance.read'))
  const groups: WorkspaceGroup[] = [
    { label: 'Workspace', links: [
      { label: 'Overview', path: '/overview', icon: 'overview', allowed: Boolean(session) },
      { label: 'Catalog', path: '/catalog', icon: 'catalog', allowed: catalog },
      { label: 'Warehouses', path: '/warehouses', icon: 'warehouse', allowed: catalog },
      { label: 'Master data', path: '/master', icon: 'box', allowed: master },
    ] },
    { label: 'Operations', links: [
      { label: 'Inbound', path: '/inbound', icon: 'inbound', allowed: inbound },
      { label: 'Inventory', path: '/inventory', icon: 'inventory', allowed: inventory },
      { label: 'Outbound', path: '/outbound', icon: 'outbound', allowed: outbound },
      { label: 'Waves', path: '/outbound/waves/planner', icon: 'waves', allowed: waves },
      { label: 'Execution', path: '/execution', icon: 'tasks', allowed: execution },
      { label: 'RF Terminal', path: '/execution/rf-picking', icon: 'terminal', allowed: session && executionViews
        .some(view => view.path === 'rf-picking' && hasPermission(session, view.permission)) },
      { label: 'Shipping', path: '/shipping', icon: 'truck', allowed: shipping },
    ] },
    { label: 'Systems', links: [
      { label: 'Console', path: '/console', icon: 'terminal', allowed: console },
      { label: 'Integrator', path: '/integrator', icon: 'integration', allowed: integration },
      { label: 'Automation', path: '/automation', icon: 'automation', allowed: automation },
    ] },
    { label: 'Intelligence', links: [
      { label: 'Knowledge Center', path: '/copilot/knowledge', icon: 'book', allowed: knowledge },
      { label: 'SQL Workbench', path: '/copilot/sql', icon: 'database', allowed: workbench },
      { label: 'AI Support Engineer', path: '/support', icon: 'support', allowed: support },
      { label: 'Recovery', path: '/support/recovery', icon: 'recovery', allowed: recovery },
      { label: 'AI Intelligence', path: '/intelligence', icon: 'chart', allowed: intelligence },
    ] },
    { label: 'Governance', links: [
      { label: 'Administration', path: '/administration', icon: 'settings', allowed: administration },
      { label: 'Identity and access', path: '/access/users', icon: 'shield', allowed: iam },
      { label: 'Audit history', path: '/audit', icon: 'history', allowed: audit },
    ] },
  ]
  const start = catalog ? '/catalog' : master ? '/master' : inventory ? '/inventory'
    : inbound ? '/inbound' : outbound ? '/outbound' : waves ? '/outbound/waves/planner'
      : execution ? '/execution' : shipping ? '/shipping' : console ? '/console' : integration ? '/integrator'
        : iam ? '/access/users' : audit ? '/audit' : knowledge ? '/copilot/knowledge'
          : workbench ? '/copilot/sql' : support ? '/support' : intelligence ? '/intelligence' : automation ? '/automation'
            : administration ? '/administration' : '/access-unavailable'

  function toggleNavigation() {
    const next = !collapsed
    localStorage.setItem('warehouseos.navigation', next ? 'compact' : 'expanded')
    setCollapsed(next)
  }

  return <div className="app-shell" data-authenticated={Boolean(session)} data-nav-collapsed={collapsed}
    onKeyDown={event => { if (event.key === 'Escape' && mobileOpen) setMobileOpen(false) }}>
    {session && <a href="#workspace-content" className="skip-link">Skip to content</a>}
    <header className="topbar">
      {session && <>
        <button className="icon-button desktop-nav-toggle" type="button"
          aria-label={collapsed ? 'Expand navigation' : 'Collapse navigation'} title={collapsed ? 'Expand navigation' : 'Collapse navigation'}
          aria-expanded={!collapsed} aria-controls="workspace-navigation" onClick={toggleNavigation}><Icon name="panel" /></button>
        <button className="icon-button mobile-nav-toggle" type="button"
          aria-label={mobileOpen ? 'Close navigation' : 'Open navigation'} aria-expanded={mobileOpen}
          aria-controls="workspace-navigation" onClick={() => setMobileOpen(open => !open)}>
          <Icon name={mobileOpen ? 'close' : 'menu'} />
        </button>
      </>}
      <Link className="topbar-brand" to={session ? '/overview' : '/'} aria-label="WarehouseOS home"><Brand /></Link>
      <BackendStatus />
      {copilot && <Copilot key={session.id} session={session} />}
      {session && <div className="account">
        <span className="account-name" title={session.displayName}>{session.displayName}</span>
        <button type="button" aria-label="Sign out" title="Sign out" onClick={logout}><Icon name="logout" size={17} /><span>Sign out</span></button>
      </div>}
    </header>
    {session && <WorkspaceNavigation groups={groups} mobileOpen={mobileOpen} closeMobile={() => setMobileOpen(false)} />}
    {session && mobileOpen && <button type="button" tabIndex={-1} aria-label="Dismiss navigation"
      className="navigation-backdrop" onClick={() => setMobileOpen(false)} />}
    <div className="shell-content" id="workspace-content" tabIndex={-1}>
    {logoutError && <p className="error-message" role="alert">{logoutError}</p>}
    {state.status === 'loading' && <main><p role="status">Checking your session…</p></main>}
    {state.status === 'error' && <main className="sign-in">
      <h1>Access unavailable</h1><p role="alert">{state.message}</p>
      {oidc.authenticated
        ? <button onClick={logout}>Sign out</button>
        : <button onClick={() => window.location.reload()}>Retry</button>}
    </main>}
    {state.status === 'signed-out' && <Routes>
      <Route path="/login" element={<SignInPage />} />
      <Route path="*" element={<Navigate to="/login" replace />} />
    </Routes>}
    {session && <Suspense fallback={<main><p role="status">Loading workspace…</p></main>}><Routes>
      <Route path="/" element={<Navigate to={start} replace />} />
      <Route path="/login" element={<Navigate to={start} replace />} />
      <Route path="/overview" element={<Overview session={session} />} />
      {catalog && <>
        <Route path="/catalog" element={<CatalogWorkspace session={session} />} />
        <Route path="/warehouses" element={<WarehousePicker />} />
      </>}
      {master && <>
        <Route path="/master" element={<MasterData session={session} />} />
        <Route path="/master/:resource" element={<MasterData session={session} />} />
        <Route path="/master/:resource/:itemId" element={<MasterData session={session} />} />
      </>}
      {inbound && <>
        <Route path="/inbound" element={<Inbound session={session} />} />
        <Route path="/inbound/:view" element={<Inbound session={session} />} />
      </>}
      {inventory && <>
        <Route path="/inventory" element={<OperationsWorkspace session={session} area="inventory" availableViews={inventoryViews} />} />
        <Route path="/inventory/:view" element={<OperationsWorkspace session={session} area="inventory" availableViews={inventoryViews} />} />
      </>}
      {outbound && <>
        <Route path="/outbound" element={<Outbound session={session} />} />
        <Route path="/outbound/:view" element={<Outbound session={session} />} />
      </>}
      {waves && <>
        <Route path="/outbound/waves" element={<WaveWorkspace session={session} />} />
        <Route path="/outbound/waves/:view" element={<WaveWorkspace session={session} />} />
      </>}
      {execution && <>
        <Route path="/execution" element={<OperationsWorkspace session={session} area="execution" availableViews={executionViews} />} />
        <Route path="/execution/:view" element={<OperationsWorkspace session={session} area="execution" availableViews={executionViews} />} />
      </>}
      {shipping && <>
        <Route path="/shipping" element={<OperationsWorkspace session={session} area="shipping" availableViews={shippingViews} />} />
        <Route path="/shipping/:view" element={<OperationsWorkspace session={session} area="shipping" availableViews={shippingViews} />} />
      </>}
      {console && <>
        <Route path="/console" element={<OperationsWorkspace session={session} area="console" availableViews={consoleViews} />} />
        <Route path="/console/:view" element={<OperationsWorkspace session={session} area="console" availableViews={consoleViews} />} />
      </>}
      {integration && <>
        <Route path="/integrator" element={<OperationsWorkspace session={session} area="integration" routePrefix="/integrator" availableViews={integrationViews} />} />
        <Route path="/integrator/:view" element={<OperationsWorkspace session={session} area="integration" routePrefix="/integrator" availableViews={integrationViews} />} />
      </>}
      {administration && <>
        <Route path="/administration" element={<Administration session={session}/>} />
        <Route path="/administration/:view" element={<Administration session={session}/>} />
      </>}
      {iam && <>
        <Route path="/access/users" element={<IdentityScreen key="users" view="users" />} />
        <Route path="/access/roles" element={<IdentityScreen key="roles" view="roles" />} />
        <Route path="/access/permissions" element={<IdentityScreen key="permissions" view="permissions" />} />
      </>}
      {audit && <Route path="/audit" element={<AuditScreen canReadSecurity={permits(session, 'audit.read')} />} />}
      {knowledge && <Route path="/copilot/knowledge" element={<KnowledgePage session={session} />} />}
      {workbench && <>
        <Route path="/copilot/sql" element={<Workbench session={session} />} />
        <Route path="/copilot/sql/explorer" element={<Workbench session={session} explorer />} />
      </>}
      {support && <>
        <Route path="/support" element={<Support session={session} />} />
        <Route path="/support/new" element={<Support session={session} />} />
        <Route path="/support/investigate" element={<Support session={session} />} />
        <Route path="/support/knowledge" element={<Support session={session} />} />
      </>}
      {recovery && <>
        <Route path="/support/recovery" element={<Recovery session={session} />} />
        <Route path="/support/recovery/approvals" element={<Recovery session={session} />} />
      </>}
      {intelligence && <>
        <Route path="/intelligence" element={<Intelligence session={session} />} />
        <Route path="/intelligence/:view" element={<Intelligence session={session} />} />
      </>}
      {automation && <Route path="/automation/*" element={<Automation session={session} />} />}
      <Route path="*" element={<main><h1>Access unavailable</h1>
        <p>Your account has no permission for this page.</p></main>} />
    </Routes></Suspense>}
    </div>
  </div>
}
