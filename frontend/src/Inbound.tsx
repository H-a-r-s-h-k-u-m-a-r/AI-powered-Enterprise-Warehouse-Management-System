import { useEffect, useId, useState } from 'react'
import type { FormEvent, KeyboardEvent, ReactNode } from 'react'
import { Link, NavLink, useParams, useSearchParams } from 'react-router-dom'
import { hasPermission, permits } from './auth'
import type { Session } from './auth'
import { CatalogError, read, request } from './catalog'
import { views, policyFields, profileFields } from './inboundViews'
import type { Action, Field, Row, View } from './inboundViews'
import { StatusBadge, isStatusField } from './Ui'

export type Page<T> = { items: T[]; page: number; size: number; totalElements: number }
export type Warehouse = { id: string; tenantId: string; tenantName: string; code: string; name: string }
type Value = string | boolean | Values[]
type Values = { [key: string]: Value }
type Editor = { action: Action; row?: Row }

const errorText = (error: unknown) => error instanceof Error ? error.message : 'The request could not be completed.'
const plain = (value: unknown) => value == null ? '—' : value === true ? 'Yes' : value === false ? 'No' : String(value)
const snake = (key: string) => key.replace(/[A-Z]/g, character => '_' + character.toLowerCase())
const human = (key: string) => key.replaceAll('_', ' ').toLowerCase().replace(/^\w/, c => c.toUpperCase())
export const warehouseUrl = (area: string, tenant: string, warehouse: string) =>
  '/api/v1/' + area + '/tenants/' + tenant + '/warehouses/' + warehouse

export function params(values: Record<string, string | number | undefined>) {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) if (value !== undefined && value !== '') query.set(key, String(value))
  return query.toString()
}

export function useData<T>(path: string, refresh = 0) {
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
    const value = row?.[field.rowKey ?? snake(field.name)]
    if (field.type === 'lines') return [field.name, field.optional ? [] : [defaults(field.children ?? [])]]
    if (field.type === 'flag') return [field.name, value == null ? field.initial === true : value === true]
    if (field.type === 'time' && typeof value === 'string') {
      const date = new Date(value)
      if (Number.isNaN(date.valueOf())) return [field.name, '']
      date.setMinutes(date.getMinutes() - date.getTimezoneOffset())
      return [field.name, date.toISOString().slice(0, 16)]
    }
    return [field.name, value == null ? field.initial ?? '' : String(value)]
  }))
}

function payload(fields: Field[], values: Values): Record<string, unknown> {
  const result: Record<string, unknown> = {}
  for (const field of fields) {
    const value = values[field.name]
    if (value === '' || value === undefined) continue
    const flatten = field.flatten
    if (Array.isArray(value)) result[field.name] = flatten
      ? value.map(row => row[flatten]) : value.map(row => payload(field.children ?? [], row))
    else if (field.type === 'codes') result[field.name] = String(value).split(/[\s,]+/).filter(Boolean)
    else if (field.type === 'json') {
      try { result[field.name] = JSON.parse(String(value)) }
      catch { throw new Error(field.label + ' must contain valid JSON.') }
    }
    else if (field.type === 'time') result[field.name] = new Date(String(value)).toISOString()
    else result[field.name] = value
  }
  return result
}

function Reference({ id, root, field, value, change, parent }: {
  id: string; root: string; field: Field; value: string; change: (value: string) => void; parent?: string
}) {
  const [q, setQ] = useState('')
  const [search, setSearch] = useState('')
  const query = params({ page: 0, size: 30, q: search || field.referenceKind,
    status: field.referenceStatus ?? (field.referenceKind ? 'ACTIVE' : undefined), parent: field.referenceScoped ? parent : undefined,
    ...field.referenceQuery })
  const state = useData<Page<Row>>(root + '/' + field.reference + '?' + query)
  const choices = (state?.data?.items ?? []).filter(row => !field.referenceKind || row.kind === field.referenceKind)
  const key = (row: Row) => String(row[field.referenceId ?? 'id'])
  const label = (row: Row) => {
    const title = row.code ?? row.lpn_code ?? row.location_code ?? row.control_reference ?? row.business_reference ?? row.line_reference
      ?? row.trailer_reference ?? row.line_number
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

function Control({ field, root, value, change, errors, focus, parent }: {
  field: Field; root: string; value: Value; change: (value: Value) => void; errors: Record<string, string>; focus?: boolean; parent?: string
}) {
  const id = useId()
  const error = errors[field.name]
  if (field.type === 'lines') {
    const rows = Array.isArray(value) ? value : []
    return <fieldset className="ops-lines">
      <legend>{field.label}s</legend>
      {rows.map((row, index) => <section key={index} aria-label={field.label + ' ' + (index + 1)}>
        <div className="master-fields">
          {(field.children ?? []).map(child => <Control key={child.name} field={child} root={root} errors={errors} parent={parent}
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
    {field.reference ? <Reference id={id} root={root} field={field} value={String(value ?? '')} change={change} parent={parent} />
      : field.type === 'flag' ? <input id={id} type="checkbox" checked={value === true}
        onChange={event => change(event.target.checked)} />
      : field.choices ? <select id={id} required value={String(value)} onChange={event => change(event.target.value)}>
        {field.choices.map(entry => <option key={entry} value={entry}>{human(entry)}</option>)}
      </select>
      : field.type === 'codes' || field.type === 'textArea' || field.type === 'json' ? <textarea id={id} value={String(value)}
        placeholder={field.placeholder ?? (field.type === 'codes' ? 'One code per line' : undefined)} required={!field.optional}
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

export function EditorPanel({ editor, root, referenceRoot = root, initialValues, close, saved }: {
  editor: Editor; root: string; referenceRoot?: string; initialValues?: Values; close: () => void; saved: (result: Row) => void
}) {
  const { action, row } = editor
  const fields = action.fields ?? []
  const [values, setValues] = useState(() => ({ ...defaults(fields, row), ...initialValues }))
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
    try {
      const targetId = action.routeField ? values[action.routeField] : row?.id
      const target = action.route.replace('{id}', encodeURIComponent(String(targetId ?? '')))
        .replace('{waveId}', encodeURIComponent(String(row?.wave_id ?? '')))
        .replace('{cartonId}', encodeURIComponent(String(row?.carton_id ?? '')))
        .replace('{taskId}', encodeURIComponent(String(row?.task_id ?? '')))
      const headers: Record<string, string> = {}
      const bodyFields = fields.filter(field => field.name !== action.routeField)
      const data = payload(bodyFields, values)
      if (action.group) {
        const nested: Record<string, unknown> = {}
        for (const field of action.group.fields) {
          if (field in data) nested[field] = data[field]
          delete data[field]
        }
        data[action.group.name] = nested
      }
      let url = root + '/' + target
      let body = bodyFields.length ? JSON.stringify(data) : undefined
      if (action.csvField) {
        body = String(data[action.csvField] ?? '')
        delete data[action.csvField]
        url += '?' + params(Object.fromEntries(Object.entries(data).map(([name, value]) => [name, String(value)])))
      }
      if (bodyFields.length) headers['Content-Type'] = action.csvField ? 'text/csv; charset=UTF-8' : 'application/json'
      if (action.match !== false) headers['If-Match'] = '"' + (row?.[action.match || 'version'] ?? '0') + '"'
      if (action.idempotent) headers['Idempotency-Key'] = key
      const response = await request(url, { method: action.method ?? 'POST', headers, body })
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
        <div className="master-fields">{fields.filter(field => !field.hidden).map(field => <Control key={field.name} root={referenceRoot} field={field}
          value={values[field.name]} errors={errors} focus={scanner === field.name} parent={row?.id == null ? undefined : String(row.id)}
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

type OperationsLink = (path: string, parent?: string, plan?: string) => string

function RecordDetails({ root, view, id, close, link, audit }: {
  root: string; view: View; id: string; close: () => void; link: OperationsLink; audit?: string
}) {
  const state = useData<Row>(root + '/' + view.path + '/' + id)
  const documentText = root.startsWith('/api/v1/shipping/') && view.path === 'documents' ? state?.data?.content : undefined
  const maskedPayload = root.startsWith('/api/v1/integration/') ? state?.data?.masked_payload : undefined
  return <section className="table-panel master-editor" aria-label="Record details">
    <h2>{view.title} · Record {id}</h2>
    {state?.error ? <p role="alert">{state.error}</p> : !state?.data ? <p role="status">Loading record…</p>
      : <dl className="ops-detail">{Object.entries(state.data).filter(([field]) =>
        (field !== 'content' || !documentText) && (field !== 'masked_payload' || !maskedPayload)).map(([field, value]) =>
        <div key={field}><dt>{human(field)}</dt><dd>{plain(value)}</dd></div>)}</dl>}
    {typeof maskedPayload === 'string' && <section aria-label="Masked message payload">
      <pre className="ops-document">{maskedPayload}</pre>
    </section>}
    {typeof documentText === 'string' && <section aria-label="Internal document">
      <pre className="ops-document">{documentText}</pre>
      <a download={'warehouseos-document-' + id + '.txt'}
        href={'data:text/plain;charset=utf-8,' + encodeURIComponent(documentText)}>Download text</a>
    </section>}
    <div className="editor-actions">
      <button type="button" onClick={close}>Close details</button>
      {audit && <Link to={audit + (state?.data?.correlation_id ? '&correlationId=' + state.data.correlation_id : '')}>Audit history</Link>}
      {view.related?.length ? view.related.map(path =>
        <Link key={path} to={link(path, root.startsWith('/api/v1/waves/') && state?.data?.wave_id ? String(state.data.wave_id) : id,
          view.path === 'plans' && ['plan-details', 'candidates', 'shortages', 'replenishment'].includes(path) ? id : undefined)}>
          {human(path.replaceAll('-', '_'))}
        </Link>) : null}
    </div>
  </section>
}

function OpsList({ view, session, warehouse, link, area, availableViews, parent, initialRecord, initialQuery, initialStatus, requestFilters, waveId, planId }: {
  view: View; session: Session; warehouse: Warehouse; link: OperationsLink
  area: string; availableViews: View[]; parent?: string; initialRecord?: string; initialQuery?: string; initialStatus?: string
  requestFilters?: Record<string, string>
  waveId?: string; planId?: string
}) {
  const root = warehouseUrl(area, warehouse.tenantId, warehouse.id)
  const isInbound = area === 'inbound'
  const inboundDiagnostics = isInbound && view.path === 'diagnostics'
  const [editor, setEditor] = useState<Editor>()
  const [record, setRecord] = useState(initialRecord)
  const [search, setSearch] = useState(initialQuery ?? '')
  const [q, setQuery] = useState(initialQuery ?? '')
  const [status, setStatus] = useState(initialStatus ?? '')
  const [filterInput, setFilterInput] = useState<Values>(() => defaults(view.requestFilters ?? [],
    Object.fromEntries(Object.entries(requestFilters ?? {}).map(([name, value]) => [snake(name), value]))))
  const [appliedFilters, setAppliedFilters] = useState<Record<string, string>>(() => ({ ...requestFilters }))
  const [page, setPage] = useState(0)
  const [refresh, setRefresh] = useState(0)
  const [notice, setNotice] = useState('')
  const [printable, setPrintable] = useState<{barcode: string; url: string}>()
  const [idleMinutes, setIdleMinutes] = useState('120')
  const [window, setWindow] = useState('120')
  const state = useData<Page<Row>>(root + '/' + (view.parent ?? view.path) + '?' + params({ page, size: 20, q, status, parent, waveId, planId,
    idleMinutes: inboundDiagnostics ? window : undefined, ...appliedFilters, ...view.query }), refresh)
  const currentPolicy = useData<Row>(view.path === 'policy-revisions' && !isInbound ? root + '/policy' : '', refresh)
  const inboundPolicy = useData<Page<Row>>(view.path === 'policy-revisions' && isInbound ? root + '/policy-revisions?size=1' : '', refresh)
  const allowed = (permission: string) => permits(session, permission, warehouse.tenantId, warehouse.id)
  const begin = (action: Action, row?: Row) => { setNotice(''); setEditor({ action, row }) }
  const actions = view.actions ? [...view.actions] : []
  let create = view.create
  if (isInbound && view.path === 'policy-revisions') {
    create = { label: 'Save policy revision', route: 'policy', permission: 'inbound.policy.write', method: 'PUT',
      match: 'revision', fields: policyFields }
  }
  if (isInbound && view.path === 'location-profiles') {
    create = { label: 'Configure location', route: 'location-profiles/{id}', permission: 'inbound.policy.write', method: 'PUT',
      routeField: 'locationId', fields: [{ name: 'locationId', label: 'Location', reference: 'locations' }, ...profileFields] }
    actions.push({ label: 'Edit location', route: 'location-profiles/{id}', permission: 'inbound.policy.write',
      method: 'PUT', fields: profileFields })
  }
  const visibleActions = actions.filter(action => allowed(action.permission)
    && (!action.additionalPermission || allowed(action.additionalPermission)))
  const matching = (action: Action, row: Row) => (!action.states || action.states.includes(String(row.status)))
    && (!action.ownerField || row[action.ownerField] === session.id)
    && (!action.excludeActorField || row[action.excludeActorField] !== session.id)
    && Object.entries(action.requires ?? {}).every(([key, value]) => row[key] === value)
    && (view.path !== 'putaway-tasks' || !row.assigned_actor_id || row.assigned_actor_id === session.id)
  const results = state?.data?.items ?? []
  return <section className="catalog" data-navigation-id={view.navigationId}>
    <div className="catalog-heading"><div><h1>{view.title}</h1>
      {state?.data && <p className="record-count">{state.data.totalElements} records</p>}</div>
      <div className="editor-actions">{(create ? [create] : view.creates ?? []).filter(action => allowed(action.permission)).map(action =>
        <button key={action.label} className="primary"
          disabled={Boolean(editor) || !state?.data || view.path === 'policy-revisions' && !(inboundPolicy?.data || currentPolicy?.data)}
          onClick={() => begin(action, isInbound ? inboundPolicy?.data?.items[0] : currentPolicy?.data)}>{action.label}</button>)}</div>
    </div>
    {view.related && <nav className="admin-nav" aria-label="Related records">
      {view.related.map(path => availableViews.find(entry => entry.path === path)).filter(entry => entry && allowed(entry.permission))
        .map(entry => entry && <NavLink key={entry.path} to={link(entry.path)}>{entry.title}</NavLink>)}
    </nav>}
    {(parent || waveId || planId) && <p><Link to={link(view.path)}>Show all records</Link></p>}
    {view.path === 'diagnostics' && <p className="ops-rule-note">Findings come from fixed checks on current warehouse records.</p>}
    <form className="master-filters" onSubmit={event => {
      event.preventDefault()
      setPage(0); setQuery(search); setWindow(idleMinutes)
      setAppliedFilters(Object.fromEntries(Object.entries(payload(view.requestFilters ?? [], filterInput))
        .map(([field, value]) => [field, String(value)])))
    }}>
      <label>Search records<input type="search" value={search} maxLength={100} onChange={event => setSearch(event.target.value)} /></label>
      {view.filters && <label>{view.path === 'diagnostics' ? 'Finding' : 'Status'}
        <select aria-label={view.path === 'diagnostics' ? 'Finding' : 'Status'} value={status}
          onChange={event => { setStatus(event.target.value); setPage(0) }}>
          <option value="">All</option>{view.filters.map(entry => <option key={entry} value={entry}>{human(entry)}</option>)}
        </select></label>}
      {inboundDiagnostics && <label>Idle minutes<input type="number" min={1} max={43200}
        value={idleMinutes} onChange={event => setIdleMinutes(event.target.value)} /></label>}
      {view.requestFilters?.map(field => <Control key={field.name} root={root} field={{ ...field, optional: true }}
        value={filterInput[field.name]} errors={{}}
        change={value => setFilterInput(previous => ({ ...previous, [field.name]: value }))} />)}
      <button type="submit">Search</button>
    </form>
    {notice && <p role="status" className="notice">{notice}</p>}
    {printable && <section className="table-panel master-editor" aria-label="Printable internal label">
      <h2>Internal label {printable.barcode}</h2>
      <img src={printable.url} alt={'Code 39 barcode ' + printable.barcode} />
      <div className="editor-actions">
        <button type="button" onClick={() => {
          const preview = globalThis.window.open('', '_blank')
          if (!preview) {
            setNotice('Allow the print preview window and try again.')
            return
          }
          preview.opener = null
          preview.document.title = 'Internal label ' + printable.barcode
          const barcode = preview.document.createElement('img')
          barcode.alt = printable.barcode
          barcode.onload = () => preview.print()
          preview.document.body.appendChild(barcode)
          barcode.src = printable.url
        }}>Print label</button>
        <button type="button" onClick={() => setPrintable(undefined)}>Close preview</button>
      </div>
    </section>}
    {editor && <EditorPanel editor={editor} root={root} close={() => setEditor(undefined)} saved={result => {
      setNotice(result.status === 'NO_LOCATION' ? 'No eligible location. Review Putaway Candidates.'
        : isInbound && result.lpn_code ? 'Received LPN ' + result.lpn_code : 'Changes saved.')
      if (area === 'execution' && typeof result.svg === 'string' && typeof result.barcode === 'string') {
        setPrintable({barcode: result.barcode, url: 'data:image/svg+xml,' + encodeURIComponent(result.svg)})
      }
      setEditor(undefined); setRefresh(value => value + 1)
    }} />}
    {record && <RecordDetails root={root} view={{...view, path: view.parent ?? view.path,
      related: view.related?.filter(path => availableViews.some(entry => entry.path === path && allowed(entry.permission))) }}
      id={record} close={() => setRecord(undefined)} link={link}
      audit={allowed('audit.read') ? '/audit?' + params({warehouseId: warehouse.id}) : undefined} />}
    {state?.error ? <p role="alert" className="state-panel">{state.error}</p>
      : !state?.data ? <p role="status" className="state-panel">Loading records…</p>
      : <section className="table-panel" aria-label={view.title + ' results'}>
        {!results.length ? <p className="state-panel">No records in this view.</p>
          : <div className="table-scroll"><table><thead><tr>
            {view.columns.map(column => <th scope="col" key={column}>{human(column)}</th>)}
            {(visibleActions.length > 0 || view.detail) && <th scope="col">Actions</th>}
          </tr></thead><tbody>{results.map(row => <tr key={String(row.id) + ':' + (row.kind ?? '')}>
            {view.columns.map(column => <td key={column}>{isStatusField(column) && typeof row[column] === 'string'
              ? <StatusBadge value={String(row[column])} /> : plain(row[column])}</td>)}
            {(visibleActions.length > 0 || view.detail) && <td className="row-actions">
              {view.detail && <button type="button" onClick={() => setRecord(String(row.id))}>View record</button>}
              {visibleActions.filter(action => matching(action, row)).map(action =>
                <button key={action.label} disabled={Boolean(editor)}
                  onClick={() => begin(action, (action.route.startsWith('location-profiles') || action.route.startsWith('pick-locations')
                    || area === 'execution' && action.route === 'locations/{id}')
                    ? { ...row, id: row.location_id } : row)}>{action.label}</button>)}
            </td>}
          </tr>)}</tbody></table></div>}
        {(page > 0 || state.data.totalElements > state.data.size) && <nav className="pagination" aria-label={isInbound ? 'Inbound pagination' : 'Inventory pagination'}>
          <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page + 1}</span>
          <button disabled={(page + 1) * state.data.size >= state.data.totalElements} onClick={() => setPage(page + 1)}>Next</button>
        </nav>}
      </section>}
  </section>
}

type WorkspaceView = { view: View; warehouse: Warehouse; session: Session; link: OperationsLink }

export function OperationsWorkspace({ session, area, availableViews, render, routePrefix }: {
  session: Session; area: string; availableViews: View[]; render?: (view: WorkspaceView) => ReactNode; routePrefix?: string
}) {
  const { view: path } = useParams()
  const [searchParams, setSearchParams] = useSearchParams()
  const [draft, setDraft] = useState('')
  const [q, setQ] = useState('')
  const choices = useData<Page<Warehouse>>('/api/v1/' + area + '/warehouses?' + params({ q, size: 50 }))
  const tenant = searchParams.get('tenant')
  const warehouseId = searchParams.get('warehouse')
  const selected = choices?.data?.items.find(row => row.id === warehouseId && row.tenantId === tenant)
  const warehouse = selected ?? (tenant && warehouseId && /^[1-9]\d{0,18}$/.test(tenant) && /^[1-9]\d{0,18}$/.test(warehouseId)
    ? { id: warehouseId, tenantId: tenant, name: 'Warehouse #' + warehouseId, tenantName: '', code: '' }
    : choices?.data?.items[0])
  const canSee = (view: View) => warehouse ? permits(session, view.permission, warehouse.tenantId, warehouse.id)
    : hasPermission(session, view.permission)
  const visible = availableViews.filter(canSee)
  const active = path ? visible.find(view => view.path === path) : visible.find(view => view.primary) ?? visible[0]
  const link: OperationsLink = (resource, parent, plan) => {
    const queryValue = area === 'outbound' && resource === 'order-details' || area === 'waves' && resource === 'waves'
      || area === 'shipping' && ['shipment-details', 'load-details'].includes(resource)
      || area === 'integration' && ['transaction-details', 'payloads'].includes(resource)
      ? { record: parent }
      : area === 'waves' && !['selection-rules', 'allocation-rules', 'pick-locations', 'order-lines'].includes(resource)
        ? { waveId: parent } : { parent }
    return (routePrefix ?? '/' + area) + '/' + resource + (warehouse
      ? '?' + params({ tenant: warehouse.tenantId, warehouse: warehouse.id, ...queryValue, planId: plan }) : '')
  }
  const parent = searchParams.get('parent') ?? undefined
  const waveId = area === 'waves' ? searchParams.get('waveId') ?? undefined : undefined
  const planId = area === 'waves' ? searchParams.get('planId') ?? undefined : undefined
  const selectedRecord = searchParams.get('record') ?? undefined
  const record = selectedRecord && /^[1-9]\d{0,18}$/.test(selectedRecord) ? selectedRecord : undefined
  const supportsFilters = ['shipping', 'console', 'integration', 'inventory', 'execution'].includes(area)
  const initialQuery = supportsFilters ? searchParams.get('q')?.slice(0, 100) : undefined
  const initialStatus = supportsFilters ? searchParams.get('status')?.slice(0, 40) : undefined
  const requestFilters = active?.requestFilters && Object.fromEntries(active.requestFilters.flatMap(field => {
    const value = searchParams.get(field.name)
    return value ? [[field.name, value]] : []
  }))
  const title = area === 'integration' ? 'Integrator' : human(area)
  return <div className="workspace">
    <aside className="sidebar"><nav aria-label={title}><h2>{title}</h2><ol>
      {visible.filter(view => view.primary).map(view => <li key={view.path}><NavLink to={link(view.path)}>
        {view.title}</NavLink></li>)}</ol></nav></aside>
    <main>
      <form className="master-scope" onSubmit={event => { event.preventDefault(); setQ(draft) }}>
        <label htmlFor={area + '-warehouse'}>Warehouse</label>
        <select id={area + '-warehouse'} value={warehouse ? warehouse.tenantId + ',' + warehouse.id : ''}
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
      {!warehouse && !choices ? <p role="status">Loading {area} warehouses…</p>
        : !warehouse ? <p className="state-panel">No {area} warehouse access.</p>
        : !active ? <p role="alert">This view is unavailable in the selected warehouse.</p>
        : render?.({view: active, warehouse, session, link}) ?? <OpsList
          key={[warehouse.id, active.path, parent, record, initialQuery, initialStatus, JSON.stringify(requestFilters), waveId, planId].join('/')}
          view={active} session={session} warehouse={warehouse} link={link} area={area} availableViews={availableViews}
          parent={parent} initialRecord={record} initialQuery={initialQuery} initialStatus={initialStatus}
          requestFilters={requestFilters} waveId={waveId} planId={planId} />}
    </main>
  </div>
}

export function Inbound({ session }: { session: Session }) {
  return <OperationsWorkspace session={session} area="inbound" availableViews={views} />
}
