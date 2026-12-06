import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { NavLink, useParams, useSearchParams } from 'react-router-dom'
import { hasPermission, permits } from './auth'
import type { Session } from './auth'
import { CatalogError, read } from './catalog'
import { deactivateMaster, itemSections, items, itemUrl, listMaster, root, saveMaster, tenantPath, topLevel,
  warehouseSections } from './masterApi'
import type { Definition, Field, Fields, MasterPage, MasterRecord, Status, TenantChoice, Value } from './masterApi'
import { ItemHistory, ItemQuality } from './MasterInsight'
import { StatusBadge } from './Ui'

const message = (failure: unknown) => failure instanceof Error ? failure.message : 'The request could not be completed.'

function ReferencePicker({ field, path, value, onChange }: {
  field: Field; path: string; value: Value; onChange: (value: Value) => void
}) {
  const [query, setQuery] = useState('')
  const [choices, setChoices] = useState<TenantChoice[]>([])
  const [failure, setFailure] = useState('')
  useEffect(() => {
    const pending = new AbortController()
    const wait = window.setTimeout(() => {
      const choices = field.reference === '@zones' ? read<TenantChoice[]>(path, pending.signal).then(rows =>
        rows.filter(row => (row.code + ' ' + row.name).toLowerCase().includes(query.toLowerCase())))
        : listMaster(path, 0, { q: query, sort: 'id' }, pending.signal).then(page => page.items.map(row => ({
          id: row.id, code: String(row.attributes.code ?? row.attributes.name ?? row.id), name: row.status.toLowerCase(),
        })))
      choices.then(rows => { if (!pending.signal.aborted) { setChoices(rows); setFailure('') } })
        .catch(error => { if (!pending.signal.aborted) setFailure(message(error)) })
    }, 180)
    return () => { window.clearTimeout(wait); pending.abort() }
  }, [field.reference, path, query])
  const selected = String(value ?? '')
  return <div className="reference-picker">
    <input aria-label={'Find ' + field.label.toLowerCase()} placeholder={'Find ' + field.label.toLowerCase()}
      value={query} onChange={event => setQuery(event.target.value)} />
    <select id={'master-' + field.key} value={selected} required={field.required}
      onChange={event => onChange(event.target.value || null)}>
      <option value="">Choose {field.label.toLowerCase()}</option>
      {selected && !choices.some(choice => choice.id === selected) && <option value={selected}>Record {selected}</option>}
      {choices.map(choice => <option key={choice.id} value={choice.id}>
        {choice.code} · {choice.name}
      </option>)}
    </select>
    {failure && <p className="field-error" role="alert">{failure}</p>}
  </div>
}

function MasterEditor({ definition, tenant, path, record, warehouse, baseUom, onClose, onSaved }: {
  definition: Definition; tenant: string; path: string; record?: MasterRecord
  warehouse?: string; baseUom?: string
  onClose: () => void; onSaved: (record: MasterRecord) => void
}) {
  const [values, setValues] = useState<Fields>(record?.attributes ?? Object.fromEntries(
    definition.fields.filter(field => field.type === 'boolean').map(field => [field.key, false])))
  const [status, setStatus] = useState<Status>(record?.status ?? 'ACTIVE')
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const [fields, setFields] = useState<Record<string, string>>({})
  const packaging = definition.path === 'packaging'
  function change(key: string, value: Value) {
    setValues(previous => packaging && key === 'kind' && value === 'EACH'
      ? { ...previous, kind: value, uomId: null }
      : { ...previous, [key]: value })
  }
  async function submit(event: FormEvent) {
    event.preventDefault()
    setPending(true)
    setFailure('')
    setFields({})
    try {
      onSaved(await saveMaster(path, status, values, record))
    } catch (error) {
      setFailure(message(error))
      setFields(error instanceof CatalogError ? error.fields : {})
    } finally {
      setPending(false)
    }
  }
  return <section className="master-editor table-panel" aria-label={(record ? 'Edit ' : 'Add ') + definition.singular}>
    <h2>{record ? 'Edit ' : 'Add '}{definition.singular}</h2>
    <form onSubmit={submit}>
      <fieldset disabled={pending}>
        <div className="master-fields">
          {definition.fields.map(field => {
            const value = values[field.key] ?? ''
            const id = 'master-' + field.key
            return <div key={field.key} className={field.type === 'boolean' ? 'master-flag' : undefined}>
              <label htmlFor={id}>{field.label}</label>
              {packaging && field.key === 'uomId' && values.kind === 'EACH'
                ? <input id={id} value={baseUom + ' (base unit)'} readOnly />
                : field.reference ? <ReferencePicker field={field} path={field.reference === '@zones'
                ? tenantPath(tenant) + '/warehouse-choices/' + warehouse + '/zones' : field.reference.startsWith('./')
                ? path.slice(0, path.lastIndexOf('/') + 1) + field.reference.slice(2)
                : tenantPath(tenant) + '/' + field.reference}
                value={value} onChange={next => change(field.key, next)} />
                : field.type === 'boolean' ? <input id={id} type="checkbox" checked={value === true}
                  onChange={event => change(field.key, event.target.checked)} />
                : field.options ? <select id={id} required={field.required} value={String(value)}
                  onChange={event => change(field.key, event.target.value)}>
                  <option value="">Choose {field.label.toLowerCase()}</option>
                  {field.options.map(option => <option key={option}>{option}</option>)}
                </select> : <input id={id} required={field.required} value={String(value)}
                  inputMode={field.type === 'decimal' ? 'decimal' : field.type === 'integer' ? 'numeric' : undefined}
                  aria-invalid={Boolean(fields[field.key])} aria-describedby={fields[field.key] ? id + '-error' : undefined}
                  onChange={event => change(field.key, event.target.value)} />}
              {fields[field.key] && <p className="field-error" id={id + '-error'}>{fields[field.key]}</p>}
            </div>
          })}
          <div><label htmlFor="master-status">Status</label>
            <select id="master-status" value={status} onChange={event => setStatus(event.target.value as Status)}>
              <option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option>
            </select></div>
        </div>
        {failure && <p role="alert" className="error-message">{failure}</p>}
        <div className="editor-actions">
          <button type="button" onClick={onClose}>Cancel</button>
          <button className="primary" type="submit">{pending ? 'Saving…' : 'Save'}</button>
        </div>
      </fieldset>
    </form>
  </section>
}

function PackagingUnit({ path, warehouseContext }: { path: string; warehouseContext?: string }) {
  const [label, setLabel] = useState('Loading unit…')
  useEffect(() => {
    const pending = new AbortController()
    const query = warehouseContext ? '?' + new URLSearchParams({ warehouseContext }) : ''
    read<MasterRecord>(path + query, pending.signal).then(unit => {
      if (!pending.signal.aborted) {
        const suffix = unit.status === 'INACTIVE' ? ' (inactive)' : ''
        setLabel(unit.attributes.code + ' · ' + unit.attributes.name + suffix)
      }
    }).catch(() => { if (!pending.signal.aborted) setLabel('Unit unavailable') })
    return () => pending.abort()
  }, [path, warehouseContext])
  return label
}

function MasterList({ definition, tenant, path, editable, itemLinks, warehouseContext, warehouse, baseUom,
  creatable = editable }: {
  definition: Definition; tenant: string; path: string; editable: boolean; itemLinks?: boolean
  warehouseContext?: string; warehouse?: string; baseUom?: string; creatable?: boolean
}) {
  const [query, setQuery] = useState('')
  const [filters, setFilters] = useState({ q: '', status: '', sort: 'id', direction: 'asc' })
  const [page, setPage] = useState(0)
  const [revision, setRevision] = useState(0)
  const [result, setResult] = useState<MasterPage>()
  const [loadError, setLoadError] = useState('')
  const [notice, setNotice] = useState('')
  const [actionError, setActionError] = useState('')
  const [editor, setEditor] = useState<MasterRecord | 'new'>()
  const [deactivation, setDeactivation] = useState<MasterRecord>()
  const [deactivating, setDeactivating] = useState(false)
  useEffect(() => {
    const pending = new AbortController()
    setResult(undefined)
    setLoadError('')
    listMaster(path, page, { ...filters, warehouseContext }, pending.signal).then(response => {
      if (!pending.signal.aborted) setResult(response)
    }).catch(error => { if (!pending.signal.aborted) setLoadError(message(error)) })
    return () => pending.abort()
  }, [filters, page, path, revision, warehouseContext])

  return <section className="catalog">
    <div className="catalog-heading">
      <div><h1>{definition.title}</h1>{result && <p className="record-count">{result.totalElements} records</p>}</div>
      {creatable && <button className="primary" disabled={Boolean(editor || deactivation)
        || definition.path === 'assignments' && Boolean(result?.totalElements)}
        onClick={() => { setEditor('new'); setNotice('') }}>Add {definition.singular}</button>}
    </div>
    <form className="master-filters" onSubmit={event => { event.preventDefault(); setPage(0); setFilters({ ...filters, q: query }) }}>
      <label>Search<input type="search" value={query} onChange={event => setQuery(event.target.value)} maxLength={100} /></label>
      <label>Status<select value={filters.status}
        onChange={event => { setPage(0); setFilters({ ...filters, status: event.target.value }) }}>
        <option value="">Any status</option><option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option>
      </select></label>
      <label>Sort by<select value={filters.sort} onChange={event => { setPage(0); setFilters({ ...filters, sort: event.target.value }) }}>
        <option value="id">Record ID</option>
        {definition.columns.filter(key => ['code', 'name'].includes(key)).map(key =>
          <option key={key} value={key}>{definition.fields.find(field => field.key === key)?.label}</option>)}
        <option value="updated_at">Last updated</option>
      </select></label>
      <label>Direction<select value={filters.direction}
        onChange={event => { setPage(0); setFilters({ ...filters, direction: event.target.value }) }}>
        <option value="asc">Ascending</option><option value="desc">Descending</option>
      </select></label>
      <button type="submit">Search</button>
    </form>
    {notice && <p className="notice" role="status">{notice}</p>}
    {editor && <MasterEditor key={editor === 'new' ? 'new' : editor.id} definition={definition} tenant={tenant}
      path={path} record={editor === 'new' ? undefined : editor} warehouse={warehouse} baseUom={baseUom}
      onClose={() => setEditor(undefined)}
      onSaved={() => { if (editor === 'new') setPage(0); setEditor(undefined); setNotice('Record saved.'); setRevision(x => x + 1) }} />}
    {deactivation && <div className="table-panel master-editor">
      <p>Deactivate {String(deactivation.attributes.code ?? deactivation.attributes.name ?? 'this record')}?</p>
      {actionError && <p className="error-message" role="alert">{actionError}</p>}
      <div className="editor-actions">
        <button disabled={deactivating} onClick={() => setDeactivation(undefined)}>Cancel</button>
        <button className="danger" disabled={deactivating} onClick={async () => {
          setDeactivating(true)
          setActionError('')
          try {
            await deactivateMaster(path, deactivation)
            setDeactivation(undefined)
            setNotice('Record deactivated.')
            setRevision(x => x + 1)
          } catch (error) { setActionError(message(error)) }
          finally { setDeactivating(false) }
        }}>Confirm deactivation</button>
      </div>
    </div>}
    {loadError ? <p role="alert" className="state-panel">{loadError}</p>
      : !result ? <p role="status" className="state-panel">Loading records…</p>
      : <section className="table-panel" aria-label={definition.title + ' results'}>
        {result.items.length === 0 ? <p className="state-panel">No matching records.</p>
          : <div className="table-scroll"><table><thead><tr>
            {definition.columns.map(key => <th key={key} scope="col">{definition.fields.find(field => field.key === key)?.label}</th>)}
            <th scope="col">Status</th>{(editable || itemLinks) && <th scope="col">Actions</th>}
          </tr></thead><tbody>{result.items.map(record => <tr key={record.id}>
            {definition.columns.map(key => <td key={key}>{definition.path === 'packaging' && key === 'uomId'
              ? record.attributes.uomId == null
                ? record.attributes.kind === 'EACH' ? baseUom + ' (base unit)' : 'Unit unavailable'
                : <PackagingUnit key={String(record.attributes.uomId)} warehouseContext={warehouseContext}
                  path={path.slice(0, path.lastIndexOf('/')) + '/uoms/' + encodeURIComponent(String(record.attributes.uomId))} />
              : String(record.attributes[key] ?? '—')}</td>)}
            <td><StatusBadge value={record.status === 'ACTIVE' ? 'Active' : 'Inactive'} /></td>
            {(editable || itemLinks) && <td className="row-actions">
              {itemLinks && <NavLink to={itemUrl(tenant, record.id, warehouseContext)}>Open item</NavLink>}
              {editable && <button disabled={Boolean(editor || deactivation)} onClick={() => setEditor(record)}>Edit</button>}
              {editable && record.status === 'ACTIVE' && <button disabled={Boolean(editor || deactivation)}
                onClick={() => { setDeactivation(record); setActionError(''); setNotice('') }}>Deactivate</button>}
            </td>}
          </tr>)}</tbody></table></div>}
        {(result.totalElements > result.size || page > 0) && <nav aria-label="Master data pagination" className="pagination">
          <button disabled={page === 0 || Boolean(editor || deactivation)} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page + 1}</span>
          <button disabled={(page + 1) * result.size >= result.totalElements || Boolean(editor || deactivation)}
            onClick={() => setPage(page + 1)}>Next</button>
        </nav>}
      </section>}
  </section>
}

function ItemDetail({ tenant, id, session, warehouseContext, warehouses }: {
  tenant: string; id: string; session: Session; warehouseContext?: string; warehouses: TenantChoice[]
}) {
  const path = tenantPath(tenant) + '/items'
  const editable = permits(session, 'master.item.write', tenant)
  const [record, setRecord] = useState<MasterRecord>()
  const [failure, setFailure] = useState('')
  const [editing, setEditing] = useState(false)
  const [notice, setNotice] = useState('')
  const [section, setSection] = useState('general')
  const [warehouseId, setWarehouseId] = useState(warehouseContext ?? '')
  const configurations = warehouses.filter(choice => permits(session, 'master.warehouse.read', tenant, choice.id))
  useEffect(() => {
    const pending = new AbortController()
    const url = path + '/' + id + (warehouseContext ? '?warehouseContext=' + warehouseContext : '')
    read<MasterRecord>(url, pending.signal).then(value => { if (!pending.signal.aborted) setRecord(value) })
      .catch(error => { if (!pending.signal.aborted) setFailure(message(error)) })
    return () => pending.abort()
  }, [path, id, warehouseContext])
  if (failure) return <p className="error-message" role="alert">{failure}</p>
  if (!record) return <p role="status">Loading item…</p>
  const details = itemSections.find(entry => entry.path === section)
  const configuration = warehouseSections.find(entry => entry.path === section)
  const canEditWarehouse = permits(session, 'master.warehouse.write', tenant, warehouseId) && record.status === 'ACTIVE'
  const auditTenant = permits(session, 'audit.read', tenant)
  const auditWarehouse = warehouseContext && permits(session, 'audit.read', tenant, warehouseContext)
  return <div className="catalog">
    <NavLink to={itemUrl(tenant, undefined, warehouseContext)}>Item Master</NavLink>
    <div className="catalog-heading"><h1>{record.attributes.code} · {record.attributes.name}</h1>
      {editable && section === 'general' && <button className="primary" disabled={editing}
        onClick={() => { setEditing(true); setNotice('') }}>Edit item</button>}
    </div>
    <nav className="admin-nav" aria-label="Item sections">
      {[{ path: 'general', title: 'General information' }, ...itemSections,
        ...(configurations.length > 0 ? warehouseSections : []),
        { path: 'quality', title: 'Data quality' },
        ...(auditTenant || auditWarehouse ? [{ path: 'history', title: 'Audit history' }] : [])].map(entry =>
        <button key={entry.path} disabled={editing} aria-pressed={section === entry.path}
          onClick={() => { setSection(entry.path); setNotice('') }}>{entry.title}</button>)}
    </nav>
    {notice && <p className="notice" role="status">{notice}</p>}
    {section === 'quality' ? <ItemQuality path={path + '/' + id} warehouse={warehouseContext} />
      : section === 'history' ? <ItemHistory tenant={tenant} item={id} warehouse={auditTenant ? undefined : warehouseContext} />
      : configuration ? <>
      <div className="master-scope"><label htmlFor="configuration-warehouse">Configuration warehouse</label>
        <select id="configuration-warehouse" value={warehouseId} onChange={event => setWarehouseId(event.target.value)}>
          <option value="">Choose warehouse</option>
          {configurations.map(choice => <option key={choice.id} value={choice.id}>{choice.name} ({choice.code})</option>)}
        </select></div>
      {warehouseId && configurations.some(choice => choice.id === warehouseId)
        ? <MasterList key={configuration.path + '/' + warehouseId} definition={configuration} tenant={tenant}
          path={path + '/' + id + '/warehouses/' + warehouseId + '/' + configuration.path} warehouse={warehouseId}
          editable={canEditWarehouse} creatable={canEditWarehouse && (configuration.path !== 'assignments'
            || permits(session, 'master.warehouse.write', tenant))} />
        : <p className="state-panel">Choose a warehouse to view its configuration.</p>}
    </> : details ? <MasterList key={details.path} definition={details} tenant={tenant}
      path={path + '/' + id + '/' + details.path} warehouseContext={warehouseContext}
      baseUom={String(record.attributes.baseUom)}
      editable={editable && record.status === 'ACTIVE'} />
      : editing ? <MasterEditor definition={items} tenant={tenant} path={path} record={record}
      onClose={() => setEditing(false)} onSaved={updated => { setRecord(updated); setEditing(false); setNotice('Record saved.') }} />
      : <section className="master-editor table-panel"><h2>General information</h2>
        <dl className="master-fields">{items.fields.map(field => <div key={field.key}><dt>{field.label}</dt>
          <dd>{record.attributes[field.key] === true ? 'Yes' : record.attributes[field.key] === false
            ? 'No' : String(record.attributes[field.key] ?? '—')}</dd></div>)}
        <div><dt>Status</dt><dd><StatusBadge value={record.status === 'ACTIVE' ? 'Active' : 'Inactive'} /></dd></div></dl>
      </section>}
  </div>
}

export function MasterData({ session }: { session: Session }) {
  const { resource, itemId } = useParams()
  const [params, setParams] = useSearchParams()
  const [tenants, setTenants] = useState<TenantChoice[]>()
  const [failure, setFailure] = useState('')
  const [warehouseList, setWarehouseList] = useState<{ tenant: string; choices: TenantChoice[]; failure?: string }>()
  useEffect(() => {
    const pending = new AbortController()
    read<TenantChoice[]>(root, pending.signal).then(setTenants)
      .catch(error => { if (!pending.signal.aborted) setFailure(message(error)) })
    return () => pending.abort()
  }, [])
  const selected = params.get('tenant')
  const tenant = (selected ? tenants?.find(choice => choice.id === selected) : tenants?.[0])?.id
  const canUseWarehouses = tenant && session.grants.some(grant =>
    (grant.permission === 'master.warehouse.read' || grant.permission === 'master.item.read')
    && (grant.tenantId === null || grant.tenantId === tenant))
  useEffect(() => {
    if (!tenant || !canUseWarehouses) return
    const pending = new AbortController()
    read<TenantChoice[]>(tenantPath(tenant) + '/warehouse-choices', pending.signal)
      .then(choices => { if (!pending.signal.aborted) setWarehouseList({ tenant, choices }) })
      .catch(error => { if (!pending.signal.aborted) setWarehouseList({ tenant, choices: [], failure: message(error) }) })
    return () => pending.abort()
  }, [tenant, canUseWarehouses])
  const warehouses = warehouseList?.tenant === tenant ? warehouseList?.choices ?? [] : []
  const itemWarehouses = warehouses.filter(choice => permits(session, 'master.item.read', tenant, choice.id))
  const tenantItemRead = permits(session, 'master.item.read', tenant)
  const warehouseParameter = params.get('warehouse')
  const warehouseContext = warehouseParameter
    ? itemWarehouses.find(choice => choice.id === warehouseParameter)?.id
    : tenantItemRead ? undefined : itemWarehouses[0]?.id
  const warehouseItemRead = session.grants.some(grant => grant.permission === 'master.item.read'
    && grant.tenantId === tenant && grant.warehouseId !== null)
  const allowed = topLevel.filter(definition => tenant
    ? permits(session, 'master.' + definition.group + '.read', tenant) || definition === items && warehouseItemRead
    : hasPermission(session, 'master.' + definition.group + '.read'))
  const definition = resource ? allowed.find(entry => entry.path === resource) : allowed[0]
  return <div className="workspace">
    <aside className="sidebar"><nav aria-label="Master data"><h2>Master data</h2>
      <ol>{allowed.map(entry => <li key={entry.path}>
        <NavLink to={'/master/' + entry.path + (tenant ? '?tenant=' + tenant : '')}>{entry.title}</NavLink>
      </li>)}</ol>
    </nav></aside>
    <main>
      {failure ? <p role="alert">{failure}</p> : !tenants ? <p role="status">Loading tenant scopes…</p>
        : tenants.length === 0 ? <p className="state-panel">No tenant scope is available.</p>
        : <><div className="master-scope"><label htmlFor="master-tenant">Tenant</label>
          <select id="master-tenant" value={tenant ?? ''} onChange={event => setParams({ tenant: event.target.value })}>
            {!tenant && <option value="">Choose tenant</option>}
            {tenants.map(choice => <option key={choice.id} value={choice.id}>{choice.name} ({choice.code})</option>)}
          </select></div>
          {tenant && definition === items && itemWarehouses.length > 0 && <div className="master-scope">
            <label htmlFor="master-warehouse">Item view</label>
            <select id="master-warehouse" value={warehouseContext ?? ''} onChange={event => {
              const next = event.target.value
              setParams(next ? { tenant, warehouse: next } : { tenant })
            }}>
              {tenantItemRead && <option value="">All tenant items</option>}
              {itemWarehouses.map(choice => <option key={choice.id} value={choice.id}>{choice.name} ({choice.code})</option>)}
            </select></div>}
          {warehouseList?.tenant === tenant && warehouseList?.failure && <p role="alert">{warehouseList.failure}</p>}
          {!tenant || !definition || itemId && definition !== items ? <p role="alert">This master data scope is unavailable.</p>
            : definition === items && !warehouseContext && (!tenantItemRead || warehouseParameter) ?
              <p role="status">{warehouseList?.tenant !== tenant ? 'Loading warehouse scopes…' : 'Choose an authorized warehouse.'}</p>
            : itemId ? <ItemDetail key={tenant + '/' + itemId + '/' + warehouseContext} tenant={tenant} id={itemId}
              session={session} warehouseContext={warehouseContext} warehouses={warehouses} />
            : <MasterList key={tenant + '/' + definition.path + '/' + warehouseContext} tenant={tenant} definition={definition}
              path={tenantPath(tenant) + '/' + definition.path} itemLinks={definition === items}
              warehouseContext={definition === items ? warehouseContext : undefined}
              editable={permits(session, 'master.' + definition.group + '.write', tenant)}
              creatable={(definition !== items || !warehouseContext)
                && permits(session, 'master.' + definition.group + '.write', tenant)} />}
        </>}
    </main>
  </div>
}
