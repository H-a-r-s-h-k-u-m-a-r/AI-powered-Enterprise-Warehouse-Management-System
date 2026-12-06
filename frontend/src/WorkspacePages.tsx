import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { read } from './catalog'

export type ResultPage<Item> = { items: Item[]; page: number; size: number; totalElements: number }

export function useResource<Item>(path: string, revision = 0) {
  const [loaded, setLoaded] = useState<{ key: string; data?: Item; error?: string }>()
  const key = path + ':' + revision
  useEffect(() => {
    const pending = new AbortController()
    read<Item>(path, pending.signal)
      .then(data => { if (!pending.signal.aborted) setLoaded({ key, data }) })
      .catch(error => {
        if (!pending.signal.aborted) setLoaded({ key, error: error instanceof Error ? error.message : 'Request failed.' })
      })
    return () => pending.abort()
  }, [key, path])
  return loaded?.key === key ? loaded : undefined
}

export function Pager({ page, size, totalElements, onPage }: {
  page: number; size: number; totalElements: number; onPage: (page: number) => void
}) {
  const totalPages = Math.ceil(totalElements / size)
  if (totalPages < 2 && page === 0) return null
  return <nav className="pagination" aria-label="Pagination">
    <button disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</button>
    <span>Page {page + 1} of {Math.max(totalPages, page + 1)}</span>
    <button disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>Next</button>
  </nav>
}

export type WarehouseChoice = {
  tenantId: string; tenantName: string; companyId: string; companyName: string
  id: string; code: string; name: string
}

export function WarehousePicker() {
  const [page, setPage] = useState(0)
  const result = useResource<ResultPage<WarehouseChoice>>('/api/v1/me/warehouses?page=' + page)

  return <main className="full-page">
    <div className="catalog-heading"><h1>Select a warehouse</h1><Link to="/catalog">Open tenant catalog</Link></div>
    {!result && <p role="status">Loading warehouses…</p>}
    {result?.error && <p className="error-message" role="alert">{result.error}</p>}
    {result?.data && <section className="table-panel">
      {result.data.items.length === 0 && <p className="state-panel">No warehouse is available to this account.</p>}
      {result.data.items.length > 0 && <div className="table-scroll"><table>
        <thead><tr><th>Warehouse</th><th>Company</th><th>Tenant</th><th>Catalog</th></tr></thead>
        <tbody>{result.data.items.map(item => <tr key={item.id}>
          <td>{item.name} <small className="record-code">{item.code} · ID {item.id}</small></td>
          <td>{item.companyName}</td><td>{item.tenantName} <small>ID {item.tenantId}</small></td>
          <td><Link to={'/catalog?scope=' + [item.tenantId, item.companyId, item.id].join(',')}>Open zones</Link></td>
        </tr>)}</tbody>
      </table></div>}
      <Pager {...result.data} onPage={setPage} />
    </section>}
  </main>
}

type AuditEvent = {
  id: string; actorId: string | null; action: string; entityType?: string; entityId?: string
  tenantId: string | null; warehouseId: string | null; correlationId: string; occurredAt: string
  beforeValues?: object | null; afterValues?: object | null
}

export function AuditScreen({ canReadSecurity }: { canReadSecurity: boolean }) {
  const [params, setParams] = useSearchParams()
  const security = canReadSecurity && params.get('view') === 'security'
  const warehouse = params.get('warehouseId')
  const correlation = params.get('correlationId')
  const [page, setPage] = useState(0)
  const path = '/api/v1/audit/' + (security ? 'security' : 'events') + '?page=' + page
    + (!security && warehouse ? '&warehouseId=' + encodeURIComponent(warehouse) : '')
    + (!security && correlation ? '&correlationId=' + encodeURIComponent(correlation) : '')
  const result = useResource<ResultPage<AuditEvent>>(path)

  function select(showSecurity: boolean) {
    setPage(0)
    setParams(showSecurity ? { view: 'security' } : {})
  }

  return <main className="full-page">
    <div className="catalog-heading"><h1>Audit history</h1></div>
    {canReadSecurity && <div className="editor-actions audit-tabs">
      <button aria-pressed={!security} onClick={() => select(false)}>Business events</button>
      <button aria-pressed={security} onClick={() => select(true)}>Security events</button>
    </div>}
    {warehouse && !security && <p><Link to="/audit" onClick={() => setPage(0)}>Remove warehouse filter</Link></p>}
    {correlation && !security && <p>Correlation ID <code>{correlation}</code></p>}
    {!result && <p role="status">Loading audit events…</p>}
    {result?.error && <p className="error-message" role="alert">{result.error}</p>}
    {result?.data && <section className="table-panel">
      {result.data.items.length === 0 ? <p className="state-panel">No audit events in the current scope.</p> : (
        <div className="table-scroll"><table>
          <thead><tr><th>Time</th><th>Action</th><th>Actor and scope</th><th>Correlation</th><th>Changes</th></tr></thead>
          <tbody>{result.data.items.map(event => <tr key={event.id}>
            <td><time dateTime={event.occurredAt}>{new Date(event.occurredAt).toLocaleString()}</time></td>
            <td>{event.action} {event.entityType} {event.entityId}</td>
            <td>Actor {event.actorId ?? 'anonymous'}<br />Tenant {event.tenantId ?? '—'} / Warehouse {event.warehouseId ?? '—'}</td>
            <td><code>{event.correlationId}</code></td>
            <td>{!security && <details><summary>View changes</summary>
              <p>Before</p><pre>{JSON.stringify(event.beforeValues, null, 2)}</pre>
              <p>After</p><pre>{JSON.stringify(event.afterValues, null, 2)}</pre>
            </details>}</td>
          </tr>)}</tbody>
        </table></div>
      )}
      <Pager {...result.data} onPage={setPage} />
    </section>}
  </main>
}
