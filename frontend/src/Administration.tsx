import { useState, type FormEvent } from 'react'
import { Link, NavLink, useParams, useSearchParams } from 'react-router-dom'
import { hasPermission, permits, type Session } from './auth'
import { request } from './catalog'
import { EditorPanel, useData, warehouseUrl } from './Inbound'
import { policyFields as receivingFields, putawayStrategyFields, type Action, type Field } from './inboundViews'
import { policyFields as inventoryFields } from './inventoryViews'
import { policyFields as outboundFields } from './outboundViews'
import { policyFields as shippingFields } from './shippingViews'
import { faceFields, policyFields as waveReleaseFields, strategyFields } from './waveViews'
import { Pager, useResource, type ResultPage } from './WorkspacePages'
import { StatusBadge, isStatusField } from './Ui'

type Warehouse = { id: string; tenantId: string; companyId: string; code: string; name: string }
type Value = string | number | boolean | null
type Row = Record<string, Value>
type Revision = { revision: number; value: number | boolean | null; inherit: boolean; correlationId: string; createdAt: string }
type Setting = { localVersion: number; local: Revision | null; effective: { source: string; value: number | boolean; revision: Revision | null } }
type Operations = { observed_at: string; correlation_id: string; http: Row; database: Row; database_size: Row; connection_pool: Row; recent_operations: Row[] }
const fields = {
  OPERATIONS_LOG_RETENTION_DAYS: 'Operational log retention days',
  OPERATIONS_RETENTION_PREVIEW: 'Retention preview',
} as const
type SettingCode = keyof typeof fields
const readPermission = 'administration.config.read'
const managePermission = 'administration.config.manage'
const metricsPermission = 'operations.instance.read'
const draftPolicies = {
  RECEIVING: { permission: 'inbound.policy.write', fields: receivingFields },
  INVENTORY: { permission: 'inventory.policy', fields: inventoryFields },
  OUTBOUND: { permission: 'outbound.policy', fields: outboundFields },
  SHIPPING: { permission: 'shipping.configure', fields: shippingFields },
  ALLOCATION: { permission: 'wave.template', fields: strategyFields },
  WAVE_RELEASE: { permission: 'wave.template', fields: waveReleaseFields },
  PUTAWAY: { permission: 'inbound.policy.write', fields: putawayStrategyFields },
  PICKING: { permission: 'wave.template', fields: faceFields },
  AUTOMATION: { permission: 'automation.manage', fields: [
    { name: 'heartbeatSeconds', label: 'Heartbeat interval in seconds', type: 'quantity' },
    { name: 'acknowledgementSeconds', label: 'Acknowledgement deadline in seconds', type: 'quantity' },
    { name: 'queueSeconds', label: 'Queue lifetime in seconds', type: 'quantity' },
  ] satisfies Field[] },
}
type DraftFamily = keyof typeof draftPolicies
type KeyedFamily = 'ALLOCATION' | 'WAVE_RELEASE' | 'PICKING' | 'AUTOMATION'
type ZoneRule = { zoneId: string; allowed: boolean; priority: string }
type Draft = {
  id: string; version: string; status: string; base_revision: string; installed_revision: string | null
  created_at: string; creation_correlation_id: string; policy: Record<string, Value | string[] | ZoneRule[]>
}
const isDraftFamily = (family: string): family is DraftFamily => Object.hasOwn(draftPolicies, family)
const numericPolicyKey = { PICKING: 'Location ID', AUTOMATION: 'Controller ID' } as const
const isNumericPolicy = (family: string): family is keyof typeof numericPolicyKey => Object.hasOwn(numericPolicyKey, family)
const isKeyedFamily = (family: string): family is KeyedFamily => family === 'ALLOCATION' || family === 'WAVE_RELEASE'
  || isNumericPolicy(family)
const label = (code: string) => code.toLowerCase().replaceAll('_', ' ').replace(/^./, character => character.toUpperCase())
const format = (value?: Value) => value == null ? '—' : typeof value === 'boolean' ? (value ? 'Yes' : 'No') : String(value)

function Table({ columns, rows }: { columns: string[]; rows: Row[] }) {
  if (!rows.length) return <p>No records found.</p>
  return <div className="table-scroll"><table><thead><tr>{columns.map(column => <th key={column}>{label(column)}</th>)}</tr></thead>
    <tbody>{rows.map((row, index) => <tr key={String(row.id ?? row.revision ?? row.signal ?? index)}>
      {columns.map(column => <td key={column}>{isStatusField(column) && typeof row[column] === 'string'
        ? <StatusBadge value={String(row[column])} /> : format(row[column])}</td>)}
    </tr>)}</tbody></table></div>
}

function RequestState({ result }: { result?: { error?: string } }) {
  return !result ? <p role="status">Loading…</p> : result.error ? <p className="error-message" role="alert">{result.error}</p> : null
}

export function Administration({ session }: { session: Session }) {
  const { view } = useParams()
  const [query, setQuery] = useSearchParams()
  const [warehousePage, setWarehousePage] = useState(0)
  const scoped = hasPermission(session, readPermission)
  const instance = permits(session, metricsPermission)
  const active = view ?? (scoped ? 'settings' : 'health')
  return <main className="sql-workbench" data-navigation-id="ENTERPRISE_ADMINISTRATION">
    <div className="sql-heading"><h1>Enterprise Administration</h1><div className="sql-actions">
      {permits(session, 'iam.manage') && <Link to="/access/users">User administration</Link>}
      {hasPermission(session, 'audit.read') && <Link to="/audit">Audit history</Link>}
    </div></div>
    <nav className="sql-actions" aria-label="Administration">
      {scoped && <><NavLink to={'/administration/settings?' + query}>Effective configuration</NavLink>
        <NavLink to={'/administration/policies?' + query}>Policy history</NavLink>
        {hasPermission(session, 'console.read') && <NavLink to={'/administration/maintenance?' + query}>Maintenance status</NavLink>}</>}
      {instance && <NavLink to={'/administration/health?' + query}>System and database health</NavLink>}
    </nav>
    {active === 'health' && instance ? <InstanceHealth /> : scoped && ['settings', 'policies', 'maintenance'].includes(active)
      ? <ScopedWorkspace session={session} view={active} currentId={query.get('warehouse') ?? ''} page={warehousePage}
        policyFamily={query.get('family') ?? ''}
        changePage={setWarehousePage} select={wh => setQuery(wh ? { tenant: wh.tenantId, warehouse: wh.id } : {})}/>
      : <p role="alert">This administration view is unavailable to this account.</p>}
  </main>
}

function ScopedWorkspace({ session, view, currentId, page, policyFamily, changePage, select }: {
  session: Session; view: string; currentId: string; page: number; policyFamily: string
  changePage: (page: number) => void; select: (wh?: Warehouse) => void
}) {
  const result = useResource<ResultPage<Warehouse>>('/api/v1/me/warehouses?size=50&page=' + page)
  const choices = result?.data?.items.filter(wh => permits(session, readPermission, wh.tenantId, wh.id)) ?? []
  const warehouse = choices.find(wh => wh.id === currentId) ?? (currentId ? undefined : choices[0])
  const base = warehouse ? '/tenants/' + warehouse.tenantId + '/warehouses/' + warehouse.id : ''
  return <section className="sql-content">
    <RequestState result={result}/>
    <div className="sql-actions"><label>Administration warehouse<select value={warehouse?.id ?? ''}
      onChange={event => select(choices.find(wh => wh.id === event.target.value))}>
      {!warehouse && <option value="">Select a warehouse</option>}
      {choices.map(wh => <option key={wh.id} value={wh.id}>{wh.name} ({wh.code})</option>)}
    </select></label></div>
    {result?.data && <Pager {...result.data} onPage={next => { changePage(next); select() }}/>}
    {view === 'settings' && (warehouse || permits(session, readPermission)) &&
      <Settings key={warehouse?.id ?? 'system'} session={session} warehouse={warehouse}/>}
    {view === 'policies' && warehouse && <Policies key={base + '/' + policyFamily}
      base={'/api/v1/administration' + base + '/policies'} initialFamily={policyFamily} session={session} warehouse={warehouse}/>}
    {view === 'maintenance' && warehouse && permits(session, 'console.read', warehouse.tenantId, warehouse.id) &&
      <Maintenance base={'/api/v1/console' + base + '/maintenance'}/>}
  </section>
}

function Settings({ session, warehouse }: { session: Session; warehouse?: Warehouse }) {
  const [code, setCode] = useState<SettingCode>('OPERATIONS_LOG_RETENTION_DAYS')
  const [level, setLevel] = useState(warehouse ? 'WAREHOUSE' : 'SYSTEM')
  const levels = [permits(session, readPermission) && 'SYSTEM',
    warehouse && permits(session, readPermission, warehouse.tenantId) && 'TENANT',
    warehouse && permits(session, readPermission, warehouse.tenantId) && 'COMPANY',
    warehouse && 'WAREHOUSE', warehouse && 'WAREHOUSE_PROCESS', warehouse && 'ZONE', warehouse && 'ZONE_PROCESS'].filter(Boolean) as string[]
  return <>
    <h2>Effective configuration</h2>
    <div className="sql-actions"><label>Setting<select value={code} onChange={e => setCode(e.target.value as SettingCode)}>
      {Object.entries(fields).map(([key, name]) => <option key={key} value={key}>{name}</option>)}
    </select></label><label>Scope<select value={level} onChange={e => setLevel(e.target.value)}>
      {levels.map(choice => <option key={choice} value={choice}>{label(choice)}</option>)}
    </select></label></div>
    {level.startsWith('ZONE') && warehouse ? <ZoneSetting key={code + level} code={code} level={level} warehouse={warehouse} session={session}/>
      : <SettingDetail key={code + level} code={code} level={level} warehouse={warehouse} session={session}/>}
  </>
}

function ZoneSetting({ code, level, warehouse, session }: { code: SettingCode; level: string; warehouse: Warehouse; session: Session }) {
  const [zone, setZone] = useState('')
  const result = useResource<ResultPage<{ id: string; name: string }>>(`/api/v1/warehouses/${warehouse.id}/zones?size=100`)
  return <><RequestState result={result}/><label>Zone<select value={zone} onChange={e => setZone(e.target.value)}>
    <option value="">Select a zone</option>{result?.data?.items.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
  </select></label>{zone && <SettingDetail key={zone} code={code} level={level} warehouse={warehouse} zone={zone} session={session}/>}</>
}

function SettingDetail({ code, level, warehouse, zone, session }: {
  code: SettingCode; level: string; warehouse?: Warehouse; zone?: string; session: Session
}) {
  const [revision, refresh] = useState(0)
  const [page, setPage] = useState(0)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const base = '/api/v1/administration/settings/' + code
  const query = new URLSearchParams()
  const tenantId = level === 'SYSTEM' ? undefined : warehouse?.tenantId
  const warehouseId = ['SYSTEM', 'TENANT', 'COMPANY'].includes(level) ? undefined : warehouse?.id
  if (tenantId) query.set('tenantId', tenantId)
  if (warehouse && tenantId && level !== 'TENANT') query.set('companyId', warehouse.companyId)
  if (warehouseId) query.set('warehouseId', warehouseId)
  if (zone) query.set('zoneId', zone)
  if (level.endsWith('PROCESS')) query.set('process', 'OPERATIONS')
  const endpoint = base + '?' + query
  const result = useResource<Setting>(endpoint, revision)
  query.set('page', String(page))
  query.set('size', '10')
  const history = useResource<Revision[]>(base + '/history?' + query, revision)
  const setting = result?.data
  const flag = code === 'OPERATIONS_RETENTION_PREVIEW'
  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!setting) return
    const form = new FormData(event.currentTarget)
    const value = form.get('value')
    const body = form.get('inherit') ? { inherit: true } : { value: flag ? value === 'true' : Number(value) }
    setBusy(true)
    setError('')
    try {
      await request(endpoint, { method: 'PUT', headers: { 'Content-Type': 'application/json', 'If-Match': `"${setting.localVersion}"` },
        body: JSON.stringify(body) })
      setPage(0)
      refresh(previous => previous + 1)
    } catch (failure) { setError(failure instanceof Error ? failure.message : 'Could not publish the setting.') }
    finally { setBusy(false) }
  }
  return <><RequestState result={result}/>{setting && <>
    <dl><dt>Effective value</dt><dd>{format(setting.effective.value)}</dd><dt>Source</dt><dd>{label(setting.effective.source)}</dd>
      <dt>Local revision</dt><dd>{setting.localVersion || 'Inherited'}</dd></dl>
    {permits(session, managePermission, tenantId, warehouseId) && <form key={setting.localVersion} onSubmit={save}>
      <label>Value{flag ? <select name="value" defaultValue={String(setting.effective.value)}><option value="true">Enabled</option>
        <option value="false">Disabled</option></select> : <input name="value" type="number" required min={30} max={3650} step={1}
        defaultValue={Number(setting.effective.value)}/>}</label>
      <label><span><input name="inherit" type="checkbox"/> Inherit from the next scope</span></label>
      <button className="primary" disabled={busy}>Publish setting</button>
    </form>}
  </>}{error && <p className="error-message" role="alert">{error}</p>}
    <h3>Local revision history</h3><RequestState result={history}/>
    {history?.data && <><Table columns={['revision','value','inherit','correlation_id','created_at']}
      rows={history.data.map(row => ({...row, correlation_id: row.correlationId, created_at: row.createdAt}))}/>
      {page > 0 && <button onClick={() => setPage(page - 1)}>Previous revisions</button>}
      {history.data.length === 10 && <button onClick={() => setPage(page + 1)}>Older revisions</button>}</>}
  </>
}

function Policies({ base, initialFamily, session, warehouse }: {
  base: string; initialFamily: string; session: Session; warehouse: Warehouse
}) {
  const [family, setFamily] = useState(initialFamily)
  const families = useResource<string[]>(base)
  const selected = families?.data?.find(item => item === family) ?? families?.data?.[0]
  const draftFamily = selected && isDraftFamily(selected) ? selected : undefined
  const canManage = draftFamily ? permits(session, managePermission, warehouse.tenantId, warehouse.id)
    && permits(session, draftPolicies[draftFamily].permission, warehouse.tenantId, warehouse.id) : false
  return <><h2>Policy version history</h2><RequestState result={families}/>
    {selected && <><label>Policy family<select value={selected} onChange={event => setFamily(event.target.value)}>
      {families?.data?.map(item => <option key={item} value={item}>{label(item)}</option>)}
    </select></label>{selected === 'REPLENISHMENT' && <button type="button" onClick={() => setFamily('WAVE_RELEASE')}>
      Open the linked wave release policy drafts
    </button>}{isKeyedFamily(selected) ? <KeyedPolicyDrafts key={selected} base={base + '/' + selected} family={selected}
      canManage={canManage} lookupRoot={warehouseUrl('waves', warehouse.tenantId, warehouse.id)}/>
      : isDraftFamily(selected) ? <PolicyDrafts key={selected} base={base + '/' + selected} family={selected} canManage={canManage}
        lookupRoot={selected === 'PUTAWAY' ? warehouseUrl('inbound', warehouse.tenantId, warehouse.id) : undefined}/>
      : <PolicyRows key={selected} base={base + '/' + selected}/>}</>}
  </>
}

function PolicyRows({ base, revision = 0, code }: { base: string; revision?: number; code?: string }) {
  const [page, setPage] = useState(0)
  const query = new URLSearchParams({ page: String(page) })
  if (code) query.set('code', code)
  const result = useResource<ResultPage<Row>>(base + '?' + query, revision)
  return <><RequestState result={result}/>{result?.data && <>
    {result.data.items.length === 0 && <p>No published records for this policy family.</p>}
    {result.data.items.map(row => <details key={String(row.id)}><summary>{row.current_revision ? 'Current' : 'Historical'} revision {row.revision ?? row.version}
      {row.code ? ` · ${row.code}` : ''}</summary><Facts row={row}/></details>)}
    <Pager {...result.data} onPage={setPage}/></>}</>
}

function KeyedPolicyDrafts({ base, family, canManage, lookupRoot }: {
  base: string; family: KeyedFamily; canManage: boolean; lookupRoot: string
}) {
  const [code, setCode] = useState('')
  function select(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setCode(String(new FormData(event.currentTarget).get('code') ?? '').trim().toUpperCase())
  }
  return <>
    <form className="sql-actions" onSubmit={select}>
      <label>{isNumericPolicy(family) ? numericPolicyKey[family] : 'Policy code'}
        <input name="code" inputMode={isNumericPolicy(family) ? 'numeric' : 'text'} maxLength={isNumericPolicy(family) ? 19 : 60} required/>
      </label>
      <button>Show policy drafts</button>
    </form>
    {code ? <PolicyDrafts key={code} base={base} family={family} canManage={canManage} code={code} lookupRoot={lookupRoot}/>
      : <PolicyRows base={base}/>}
  </>
}

function PolicyDrafts({ base, family, canManage, code, lookupRoot }: {
  base: string; family: DraftFamily; canManage: boolean; code?: string; lookupRoot?: string
}) {
  const [revision, refresh] = useState(0)
  const [page, setPage] = useState(0)
  const [editor, setEditor] = useState<{ action: Action; row?: Row; rules?: ZoneRule[] }>()
  const { fields, permission } = draftPolicies[family]
  const filter = code ? '&code=' + encodeURIComponent(code) : ''
  const current = useResource<ResultPage<Row>>(base + '?size=1' + filter, revision)
  const drafts = useResource<ResultPage<Draft>>(base + '/drafts?page=' + page + filter, revision)
  const installed = current?.data?.items[0]
  const needsAllocationRules = canManage && family === 'ALLOCATION' && Boolean(installed)
  const needsPutawayRules = canManage && family === 'PUTAWAY' && Boolean(installed)
  const activeRules = useData<ResultPage<Row>>(needsAllocationRules && lookupRoot && installed
    ? `${lookupRoot}/allocation-rules?parent=${installed.id}&size=100` : '', revision)
  const putawayRules = useData<Row[]>(needsPutawayRules && installed ? `${base}/${installed.id}/rules` : '', revision)
  function createDraft() {
    const rules = (activeRules?.data?.items ?? putawayRules?.data)?.map(rule => ({ zoneId: String(rule.zone_id), allowed: rule.allowed === true,
      priority: String(rule.priority) }))
    const form = code && !isNumericPolicy(family) ? fields.map(field => field.name === 'code' ? { ...field, hidden: true } : field) : fields
    const row = family === 'PUTAWAY' ? { ...installed, code: null } : code ? { ...installed, code } : installed
    const route = code && isNumericPolicy(family) ? 'drafts?code=' + encodeURIComponent(code) : 'drafts'
    setEditor({ action: { label: 'Create policy draft', permission, route, fields: form, match: 'revision' }, row, rules })
  }
  function transition(row: Draft, action: 'Validate' | 'Activate' | 'Retire') {
    setEditor({ action: { label: action + ' policy draft', permission,
      route: 'drafts/{id}/' + action.toLowerCase() }, row: { id: row.id, version: row.version } })
  }
  return <>
    <PolicyRows base={base} revision={revision} code={code}/>
    <section aria-label="Policy drafts">
      <h3>Policy drafts{code ? ` for ${code}` : ''}</h3>
      <RequestState result={drafts}/>
      {current?.error && <RequestState result={current}/>}
      {needsAllocationRules && <RequestState result={activeRules}/>}
      {needsPutawayRules && <RequestState result={putawayRules}/>}
      {canManage && current?.data && (!needsAllocationRules || activeRules?.data) && (!needsPutawayRules || putawayRules?.data)
        && !editor && <button onClick={createDraft}>Create policy draft</button>}
      {editor && <EditorPanel editor={editor} root={base} referenceRoot={lookupRoot}
        initialValues={editor.rules && { rules: editor.rules }} close={() => setEditor(undefined)} saved={() => {
        setEditor(undefined)
        setPage(0)
        refresh(previous => previous + 1)
      }}/>}
      {drafts?.data && <>
        {drafts.data.items.length === 0 && <p>No policy drafts for this family.</p>}
        {drafts.data.items.map(row => <details key={row.id}>
          <summary>Draft #{row.id} · {label(row.status)} · Base revision {row.base_revision}</summary>
          <dl><dt>Published revision</dt><dd>{format(row.installed_revision)}</dd>
            <dt>Created</dt><dd>{format(row.created_at)}</dd><dt>Correlation ID</dt><dd>{format(row.creation_correlation_id)}</dd></dl>
          <Table columns={['setting', 'value']} rows={fields.filter(field => field.type !== 'lines').map(field => {
            const value = row.policy[field.name]
            return { id: field.name, setting: field.label, value: Array.isArray(value) ? value.join(', ') : value }
          })}/>
          {['ALLOCATION', 'PUTAWAY'].includes(family) && <><h4>Zone rules</h4>
            <Table columns={family === 'ALLOCATION' ? ['zone_id', 'allowed', 'priority'] : ['zone_id', 'priority']}
              rows={(row.policy.rules as ZoneRule[] | null)?.map(rule =>
              ({ id: rule.zoneId, zone_id: rule.zoneId, allowed: rule.allowed, priority: rule.priority })) ?? []}/>
          </>}
          {canManage && !editor && <div className="sql-actions">
            {row.status === 'DRAFT' && <button onClick={() => transition(row, 'Validate')}>Validate draft</button>}
            {row.status === 'VALIDATED' && <button onClick={() => transition(row, 'Activate')}>Activate draft</button>}
            {['DRAFT', 'VALIDATED'].includes(row.status) && <button onClick={() => transition(row, 'Retire')}>Retire draft</button>}
          </div>}
        </details>)}
        <Pager {...drafts.data} onPage={setPage}/>
      </>}
    </section>
  </>
}

function Facts({ row }: { row: Row }) {
  return <Table columns={['metric','value']} rows={Object.entries(row).map(([metric, value]) => ({ id: metric, metric: label(metric), value }))}/>
}

function InstanceHealth() {
  const [revision, refresh] = useState(0)
  const result = useResource<Operations>('/api/v1/operations/instance', revision)
  return <section><h2>System and database health</h2><button onClick={() => refresh(previous => previous + 1)}>Refresh metrics</button>
    <RequestState result={result}/>{result?.data && <>
      <p>Observed {result.data.observed_at} · Correlation ID {result.data.correlation_id}</p>
      <h3>HTTP requests</h3><Facts row={result.data.http}/><h3>Connection pool</h3><Facts row={result.data.connection_pool}/>
      <h3>Database diagnostics</h3><Facts row={{ ...result.data.database, ...result.data.database_size }}/>
      <h3>Recent operations</h3><Table columns={['signal','sampled','flagged','mean_ms','status']} rows={result.data.recent_operations}/>
    </>}
  </section>
}

function Maintenance({ base }: { base: string }) {
  const [page, setPage] = useState(0)
  const result = useResource<ResultPage<Row>>(base + '?page=' + page)
  return <><h2>Maintenance status</h2><RequestState result={result}/>{result?.data && <>
    <Table columns={['reason','starts_at','ends_at','active','group_id']} rows={result.data.items}/>
    <Pager {...result.data} onPage={setPage}/></>}</>
}
