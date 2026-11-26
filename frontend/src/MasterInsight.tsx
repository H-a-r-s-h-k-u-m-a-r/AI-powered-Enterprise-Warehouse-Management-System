import { useEffect, useState } from 'react'
import { read } from './catalog'

type QualityReport = { method: 'DETERMINISTIC'; findings: { code: string; detail: string }[] }
type Event = {
  id: string; occurredAt: string; action: string; actorId: string; entityType: string; correlationId: string
  beforeValues: unknown; afterValues: unknown
}
type EventPage = { items: Event[]; size: number; totalElements: number }

function useResult<Result>(path: string) {
  const [state, setState] = useState<{ path: string; data?: Result; error?: string }>()
  useEffect(() => {
    const pending = new AbortController()
    read<Result>(path, pending.signal).then(data => { if (!pending.signal.aborted) setState({ path, data }) })
      .catch(error => { if (!pending.signal.aborted) setState({ path, error: error.message }) })
    return () => pending.abort()
  }, [path])
  return state?.path === path ? state : undefined
}

export function ItemQuality({ path, warehouse }: { path: string; warehouse?: string }) {
  const url = path + '/quality' + (warehouse ? '?warehouseContext=' + warehouse : '')
  const state = useResult<QualityReport>(url)
  return <section className="master-editor table-panel">
    <h2>Data quality</h2>
    <p>Checks evaluate stored master data against fixed business rules.</p>
    {!state ? <p role="status">Checking item data…</p>
      : state.error ? <p role="alert">{state.error}</p>
      : state.data?.findings.length ? <ul>{state.data.findings.map(finding =>
        <li key={finding.code}>{finding.detail}</li>)}</ul>
      : <p role="status">No quality findings.</p>}
  </section>
}

export function ItemHistory({ tenant, item, warehouse }: { tenant: string; item: string; warehouse?: string }) {
  const [page, setPage] = useState(0)
  const query = new URLSearchParams({ tenantId: tenant, masterItemId: item, page: String(page) })
  if (warehouse) query.set('warehouseId', warehouse)
  const state = useResult<EventPage>('/api/v1/audit/events?' + query)
  return <section className="table-panel" aria-label="Item audit history">
    {!state ? <p className="state-panel" role="status">Loading item history…</p>
      : state.error ? <p className="state-panel" role="alert">{state.error}</p>
      : !state.data?.items.length ? <p className="state-panel">No audit records in this scope.</p>
      : <><div className="table-scroll"><table><thead><tr>
        <th>Time</th><th>Action</th><th>Record</th><th>Actor ID</th><th>Change</th>
      </tr></thead><tbody>{state.data.items.map(event => <tr key={event.id}>
        <td>{new Date(event.occurredAt).toLocaleString()}</td><td>{event.action}</td>
        <td>{event.entityType}</td><td>{event.actorId}</td>
        <td><details><summary>Inspect change</summary><div>Correlation ID {event.correlationId}</div>
          <div>Before</div><pre>{JSON.stringify(event.beforeValues, null, 2)}</pre>
          <div>After</div><pre>{JSON.stringify(event.afterValues, null, 2)}</pre>
        </details></td>
      </tr>)}</tbody></table></div>
      {(page > 0 || state.data.totalElements > state.data.size) && <nav className="pagination" aria-label="Item audit pagination">
        <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
        <span>Page {page + 1}</span>
        <button disabled={(page + 1) * state.data.size >= state.data.totalElements} onClick={() => setPage(page + 1)}>Next</button>
      </nav>}</>}
  </section>
}
