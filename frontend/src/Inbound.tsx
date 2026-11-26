import { useEffect, useId, useState } from 'react'
import type { FormEvent, KeyboardEvent } from 'react'
import { NavLink, useParams, useSearchParams } from 'react-router-dom'
import { hasPermission, permits } from './auth'
import type { Session } from './auth'
import { CatalogError, read, request } from './catalog'
import { views, policyFields, profileFields } from './inboundViews'
import type { Action, Field, Row, View } from './inboundViews'

type Page<T> = { items: T[]; page: number; size: number; totalElements: number }
type Warehouse = { id: string; tenantId: string; tenantName: string; code: string; name: string }
type Value = string | boolean | Values[]
type Values = { [key: string]: Value }
type Editor = { action: Action; row?: Row }
const inbound = '/api/v1/inbound'

const errorText = (error: unknown) => error instanceof Error ? error.message : 'The request could not be completed.'
const plain = (value: unknown) => value == null ? '—' : value === true ? 'Yes' : value === false ? 'No' : String(value)
const snake = (key: string) => key.replace(/[A-Z]/g, character => '_' + character.toLowerCase())
const human = (key: string) => key.replaceAll('_', ' ').toLowerCase().replace(/^\w/, c => c.toUpperCase())
const warehouseUrl = (tenant: string, warehouse: string) => inbound + '/tenants/' + tenant + '/warehouses/' + warehouse

function params(values: Record<string, string | number | undefined>) {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) if (value !== undefined && value !== '') query.set(key, String(value))
  return query.toString()
}

function useData<T>(path: string, refresh = 0) {
  const key = path + ':' + refresh
  const [state, setState] = useState<{ key: string; data?: T; error?: string }>()
  useEffect(() => {
    if (!path) return
    const pending = new AbortController()
    read<T>(path, pending.signal).then(data => {
      if (!pending.signal.aborted) setState({ key, data })
    }).catch(error => { if (!pending.signal.aborted) setState({ key, error: errorText(error) }) })
    return () => pending.abort()
  }, [path, key])
  return state?.key === key ? state : undefined
}

function defaults(fields: Field[], row?: Row): Values {
  return Object.fromEntries(fields.map(field => {
    const value = row?.[snake(field.name)]
    if (field.type === 'lines') return [field.name, field.optional ? [] : [defaults(field.children ?? [])]]
    if (field.type === 'flag') return [field.name, value === true]
    if (field.type === 'time' && typeof value === 'string') {
      const date = new Date(value)
      date.setMinutes(date.getMinutes() - date.getTimezoneOffset())
      return [field.name, date.toISOString().slice(0, 16)]
    }
    return [field.name, value == null ? field.initial ?? '' : String(value)]
  }))
}

function payload(fields: Field[], values: Values): object {
  const result: Record<string, unknown> = {}
  for (const field of fields) {
    const value = values[field.name]
    if (value === '' || value === undefined) continue
    if (Array.isArray(value)) result[field.name] = value.map(row => payload(field.children ?? [], row))
    else if (field.type === 'codes') result[field.name] = String(value).split(/[\s,]+/).filter(Boolean)
    else if (field.type === 'time') result[field.name] = new Date(String(value)).toISOString()
    else result[field.name] = value
  }
  return result
}

function Reference({ id, root, field, value, change }: {
  id: string; root: string; field: Field; value: string; change: (value: string) => void
}) {
  const [q, setQ] = useState('')
  const [search, setSearch] = useState('')
  const query = params({ page: 0, size: 30, q: search || field.referenceKind,
    status: field.referenceKind ? 'ACTIVE' : undefined })
  const state = useData<Page<Row>>(root + '/' + field.reference + '?' + query)
  const choices = (state?.data?.items ?? []).filter(row => !field.referenceKind || row.kind === field.referenceKind)
  const key = (row: Row) => String(row[field.referenceId ?? 'id'])
  const label = (row: Row) => {
    const title = row.code ?? row.lpn_code ?? row.trailer_reference ?? row.line_number
    const detail = row.name ?? row.item_code ?? (row.purchase_order_id ? 'PO ' + row.purchase_order_id : row.status)
    return [title, detail, '#' + key(row)].filter(Boolean).join(' · ')
  }
  return <div className="reference-picker">
    <div className="ops-lookup">
      <input aria-label={'Find ' + field.label.toLowerCase()} value={q}
        onChange={event => setQ(event.target.value)} onKeyDown={event => {
          if (event.key === 'Enter') { event.preventDefault(); setSearch(q) }
        }} />
      <button type="button" onClick={() => setSearch(q)}>Find</button>
    </div>
    <select id={id} required={!field.optional} value={value} onChange={event => change(event.target.value)}>
      <option value="">{state?.error ? 'Unable to load choices' : state ? 'Choose ' + field.label.toLowerCase() : 'Loading choices…'}</option>
      {value && !choices.some(row => key(row) === value) && <option value={value}>Record #{value}</option>}
      {choices.map(row => <option key={key(row)} value={key(row)}>{label(row)}</option>)}
    </select>
    {state?.error && <p className="field-error" role="alert">{state.error}</p>}
  </div>
}

function scannerAdvance(event: KeyboardEvent<HTMLInputElement>) {
  if (event.key !== 'Enter') return
  event.preventDefault()
  const controls = Array.from(event.currentTarget.form?.querySelectorAll<HTMLElement>(
    'input:not(:disabled), select:not(:disabled), textarea:not(:disabled), button[type=submit]:not(:disabled)') ?? [])
  controls[controls.indexOf(event.currentTarget) + 1]?.focus()
}

function Control({ field, root, value, change, errors, focus }: {
  field: Field; root: string; value: Value; change: (value: Value) => void; errors: Record<string, string>; focus?: boolean
}) {
  const id = useId()
  const error = errors[field.name]
  if (field.type === 'lines') {
    const rows = Array.isArray(value) ? value : []
    return <fieldset className="ops-lines">
      <legend>{field.label}s</legend>
      {rows.map((row, index) => <section key={index} aria-label={field.label + ' ' + (index + 1)}>
        <div className="master-fields">
          {(field.children ?? []).map(child => <Control key={child.name} field={child} root={root} errors={errors}
            value={row[child.name]} change={next => change(rows.map((entry, offset) =>
              offset === index ? { ...entry, [child.name]: next } : entry))} />)}
        </div>
        <button type="button" disabled={!field.optional && rows.length === 1}
          onClick={() => change(rows.filter((_, offset) => offset !== index))}>Remove {field.label.toLowerCase()}</button>
      </section>)}
      <button type="button" onClick={() => change([...rows, defaults(field.children ?? [])])}>Add {field.label.toLowerCase()}</button>
      {error && <p className="field-error" role="alert">{error}</p>}
    </fieldset>
  }
  return <div className={field.type === 'flag' ? 'master-flag' : ''}>
    <label htmlFor={id}>{field.label}</label>
    {field.reference ? <Reference id={id} root={root} field={field} value={String(value ?? '')} change={change} />
      : field.type === 'flag' ? <input id={id} type="checkbox" checked={value === true}
        onChange={event => change(event.target.checked)} />
      : field.choices ? <select id={id} required value={String(value)} onChange={event => change(event.target.value)}>
        {field.choices.map(entry => <option key={entry} value={entry}>{human(entry)}</option>)}
      </select>
      : field.type === 'codes' ? <textarea id={id} value={String(value)} placeholder="One code per line"
        onChange={event => change(event.target.value)} />
      : <input id={id} type={field.type === 'date' ? 'date' : field.type === 'time' ? 'datetime-local' : 'text'}
        required={!field.optional} value={String(value ?? '')} aria-invalid={Boolean(error)}
        aria-describedby={error ? id + '-error' : undefined} autoFocus={focus} autoComplete="off"
        inputMode={field.type === 'quantity' ? 'decimal' : undefined}
        onKeyDown={field.type === 'scanner' ? scannerAdvance : undefined}
        onChange={event => change(event.target.value)} />}
    {error && <p id={id + '-error'} className="field-error">{error}</p>}
  </div>
}

function EditorPanel({ editor, root, close, saved }: {
  editor: Editor; root: string; close: () => void; saved: (result: Row) => void
}) {
  const { action, row } = editor
  const fields = action.fields ?? []
  const [values, setValues] = useState(() => defaults(fields, row))
  const [key] = useState(() => crypto.randomUUID())
  const [error, setError] = useState('')
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [pending, setPending] = useState(false)
  const scanner = fields.find(field => field.type === 'scanner')?.name
  async function save(event: FormEvent) {
    event.preventDefault()
    setPending(true)
    setError('')
    setErrors({})
    const target = action.route.replace('{id}', String(row?.id ?? values[action.routeField ?? ''] ?? ''))
    const headers: Record<string, string> = {}
    const bodyFields = fields.filter(field => field.name !== action.routeField)
    if (bodyFields.length) headers['Content-Type'] = 'application/json'
    if (action.match !== false) headers['If-Match'] = '"' + (row?.[action.match || 'version'] ?? '0') + '"'
    if (action.idempotent) headers['Idempotency-Key'] = key
    try {
      const response = await request(root + '/' + target, { method: action.method ?? 'POST', headers,
        body: bodyFields.length ? JSON.stringify(payload(bodyFields, values)) : undefined })
      saved(await response.json() as Row)
    } catch (failure) {
      setError(errorText(failure))
      if (failure instanceof CatalogError) setErrors(failure.fields)
    } finally { setPending(false) }
  }
  return <section aria-label={action.label} className={'table-panel master-editor' + (scanner ? ' rf-form' : '')}>
    <h2>{action.label}</h2>
    {scanner && <p>Scan into the focused field. Enter advances to the next field.</p>}
    {fields.length === 0 && row && <p>Apply this action to {String(row.code ?? row.lpn_code ?? '#' + row.id)}?</p>}
    <form onSubmit={save}>
      <fieldset disabled={pending}>
        <div className="master-fields">{fields.map(field => <Control key={field.name} root={root} field={field}
          value={values[field.name]} errors={errors} focus={scanner === field.name}
          change={value => setValues(previous => ({ ...previous, [field.name]: value }))} />)}</div>
        {error && <p className="error-message" role="alert">{error}</p>}
        <div className="editor-actions">
          <button type="button" onClick={close}>Back</button>
          <button type="submit" className="primary">{pending ? 'Saving…' : 'Save ' + (scanner ? 'scan' : 'changes')}</button>
        </div>
      </fieldset>
    </form>
  </section>
}

function OpsList({ view, session, warehouse, link }: {
  view: View; session: Session; warehouse: Warehouse; link: (path: string) => string
}) {
  const root = warehouseUrl(warehouse.tenantId, warehouse.id)
  const [editor, setEditor] = useState<Editor>()
  const [search, setSearch] = useState('')
  const [q, setQuery] = useState('')
  const [status, setStatus] = useState('')
  const [page, setPage] = useState(0)
  const [refresh, setRefresh] = useState(0)
  const [notice, setNotice] = useState('')
  const [idleMinutes, setIdleMinutes] = useState('120')
  const [window, setWindow] = useState('120')
  const state = useData<Page<Row>>(root + '/' + view.path + '?' + params({ page, size: 20, q, status,
    idleMinutes: view.path === 'diagnostics' ? window : undefined }), refresh)
  const currentPolicy = useData<Page<Row>>(view.path === 'policy-revisions' ? root + '/policy-revisions?size=1' : '', refresh)
  const allowed = (permission: string) => permits(session, permission, warehouse.tenantId, warehouse.id)
  const begin = (action: Action, row?: Row) => { setNotice(''); setEditor({ action, row }) }
  const actions = view.actions ? [...view.actions] : []
  let create = view.create
  if (view.path === 'policy-revisions') {
    create = { label: 'Save policy revision', route: 'policy', permission: 'inbound.policy.write', method: 'PUT',
      match: 'revision', fields: policyFields }
  }
  if (view.path === 'location-profiles') {
    create = { label: 'Configure location', route: 'location-profiles/{id}', permission: 'inbound.policy.write', method: 'PUT',
      routeField: 'locationId', fields: [{ name: 'locationId', label: 'Location', reference: 'locations' }, ...profileFields] }
    actions.push({ label: 'Edit location', route: 'location-profiles/{id}', permission: 'inbound.policy.write',
      method: 'PUT', fields: profileFields })
  }
  const visibleActions = actions.filter(action => allowed(action.permission))
  const matching = (action: Action, row: Row) => (!action.states || action.states.includes(String(row.status)))
    && (view.path !== 'putaway-tasks' || !row.assigned_actor_id || row.assigned_actor_id === session.id)
  return <section className="catalog">
    <div className="catalog-heading"><div><h1>{view.title}</h1>
      {state?.data && <p className="record-count">{state.data.totalElements} records</p>}</div>
      {create && allowed(create.permission) && <button className="primary"
        disabled={Boolean(editor) || !state?.data || view.path === 'policy-revisions' && !currentPolicy?.data}
        onClick={() => create && begin(create, currentPolicy?.data?.items[0])}>{create.label}</button>}
    </div>
    {view.related && <nav className="admin-nav" aria-label="Related inbound records">
      {view.related.map(path => views.find(entry => entry.path === path)).filter(entry => entry && allowed(entry.permission))
        .map(entry => entry && <NavLink key={entry.path} to={link(entry.path)}>{entry.title}</NavLink>)}
    </nav>}
    {view.path === 'diagnostics' && <p className="ops-rule-note">Findings come from fixed checks on current warehouse records.</p>}
    <form className="master-filters" onSubmit={event => { event.preventDefault(); setPage(0); setQuery(search); setWindow(idleMinutes) }}>
      <label>Search records<input type="search" value={search} maxLength={100} onChange={event => setSearch(event.target.value)} /></label>
      {view.filters && <label>{view.path === 'diagnostics' ? 'Finding' : 'Status'}
        <select aria-label={view.path === 'diagnostics' ? 'Finding' : 'Status'} value={status}
          onChange={event => { setStatus(event.target.value); setPage(0) }}>
          <option value="">All</option>{view.filters.map(entry => <option key={entry} value={entry}>{human(entry)}</option>)}
        </select></label>}
      {view.path === 'diagnostics' && <label>Idle minutes<input type="number" min={1} max={43200}
        value={idleMinutes} onChange={event => setIdleMinutes(event.target.value)} /></label>}
      <button type="submit">Search</button>
    </form>
    {notice && <p role="status" className="notice">{notice}</p>}
    {editor && <EditorPanel editor={editor} root={root} close={() => setEditor(undefined)} saved={result => {
      setNotice(result.status === 'NO_LOCATION' ? 'No eligible location. Review Putaway Candidates.'
        : result.lpn_code ? 'Received LPN ' + result.lpn_code : 'Changes saved.')
      setEditor(undefined); setRefresh(value => value + 1)
    }} />}
    {state?.error ? <p role="alert" className="state-panel">{state.error}</p>
      : !state?.data ? <p role="status" className="state-panel">Loading records…</p>
      : <section className="table-panel" aria-label={view.title + ' results'}>
        {!state.data.items.length ? <p className="state-panel">No records in this view.</p>
          : <div className="table-scroll"><table><thead><tr>
            {view.columns.map(column => <th scope="col" key={column}>{human(column)}</th>)}
            {visibleActions.length > 0 && <th scope="col">Actions</th>}
          </tr></thead><tbody>{state.data.items.map(row => <tr key={String(row.id) + ':' + (row.kind ?? '')}>
            {view.columns.map(column => <td key={column}>{plain(row[column])}</td>)}
            {visibleActions.length > 0 && <td className="row-actions">
              {visibleActions.filter(action => matching(action, row)).map(action =>
                <button key={action.label} disabled={Boolean(editor)}
                  onClick={() => begin(action, action.route.startsWith('location-profiles')
                    ? { ...row, id: row.location_id } : row)}>{action.label}</button>)}
            </td>}
          </tr>)}</tbody></table></div>}
        {(page > 0 || state.data.totalElements > state.data.size) && <nav className="pagination" aria-label="Inbound pagination">
          <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page + 1}</span>
          <button disabled={(page + 1) * state.data.size >= state.data.totalElements} onClick={() => setPage(page + 1)}>Next</button>
        </nav>}
      </section>}
  </section>
}

export function Inbound({ session }: { session: Session }) {
  const { view: path } = useParams()
  const [searchParams, setSearchParams] = useSearchParams()
  const [draft, setDraft] = useState('')
  const [q, setQ] = useState('')
  const choices = useData<Page<Warehouse>>(inbound + '/warehouses?' + params({ q, size: 50 }))
  const tenant = searchParams.get('tenant')
  const warehouseId = searchParams.get('warehouse')
  const selected = choices?.data?.items.find(row => row.id === warehouseId && row.tenantId === tenant)
  const warehouse = selected ?? (tenant && warehouseId && /^[1-9]\d{0,18}$/.test(tenant) && /^[1-9]\d{0,18}$/.test(warehouseId)
    ? { id: warehouseId, tenantId: tenant, name: 'Warehouse #' + warehouseId, tenantName: '', code: '' }
    : choices?.data?.items[0])
  const canSee = (view: View) => warehouse ? permits(session, view.permission, warehouse.tenantId, warehouse.id)
    : hasPermission(session, view.permission)
  const visible = views.filter(canSee)
  const active = path ? visible.find(view => view.path === path) : visible.find(view => view.primary)
  const link = (resource: string) => '/inbound/' + resource + (warehouse
    ? '?' + params({ tenant: warehouse.tenantId, warehouse: warehouse.id }) : '')
  return <div className="workspace">
    <aside className="sidebar"><nav aria-label="Inbound"><h2>Inbound</h2><ol>
      {visible.filter(view => view.primary).map(view => <li key={view.path}><NavLink to={link(view.path)}>
        {view.title}</NavLink></li>)}</ol></nav></aside>
    <main>
      <form className="master-scope" onSubmit={event => { event.preventDefault(); setQ(draft) }}>
        <label htmlFor="inbound-warehouse">Warehouse</label>
        <select id="inbound-warehouse" value={warehouse ? warehouse.tenantId + ',' + warehouse.id : ''}
          onChange={event => { const [tenant, warehouse] = event.target.value.split(','); setSearchParams({ tenant, warehouse }) }}>
          {!warehouse && <option value="">Choose warehouse</option>}
          {warehouse && !selected && !choices?.data?.items.some(row => row.id === warehouse.id)
            && <option value={warehouse.tenantId + ',' + warehouse.id}>{warehouse.name}</option>}
          {choices?.data?.items.map(row => <option key={row.id} value={row.tenantId + ',' + row.id}>
            {row.tenantName} · {row.name} ({row.code})</option>)}
        </select>
        <input aria-label="Find warehouse" type="search" value={draft} maxLength={100} onChange={event => setDraft(event.target.value)} />
        <button type="submit">Find warehouse</button>
      </form>
      {choices?.error && <p role="alert">{choices.error}</p>}
      {!warehouse && !choices ? <p role="status">Loading inbound warehouses…</p>
        : !warehouse ? <p className="state-panel">No inbound warehouse access.</p>
        : !active ? <p role="alert">This view is unavailable in the selected warehouse.</p>
        : <OpsList key={warehouse.id + '/' + active.path} view={active} session={session} warehouse={warehouse} link={link} />}
    </main>
  </div>
}
