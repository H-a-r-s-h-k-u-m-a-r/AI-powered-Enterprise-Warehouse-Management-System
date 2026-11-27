import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { permits } from './auth'
import type { Session } from './auth'
import { request } from './catalog'
import { OperationsWorkspace, params, useData, warehouseUrl } from './Inbound'
import type { Page, Warehouse } from './Inbound'
import type { Row } from './inboundViews'
import { outboundViews } from './outboundViews'

type Filter = {
  name: string; label: string; kind?: 'date' | 'search'; choices?: string[]; resource?: string
}
const filters: Filter[] = [
  { name: 'q', label: 'Search orders', kind: 'search' },
  { name: 'orderType', label: 'Order type', resource: 'types' },
  { name: 'route', label: 'Route', resource: 'routes' },
  { name: 'destination', label: 'Destination', resource: 'destinations' },
  { name: 'eventCode', label: 'Event code' },
  { name: 'priority', label: 'Order priority', resource: 'priorities' },
  { name: 'requestedShipDate', label: 'Requested ship date', kind: 'date' },
  { name: 'lateShipDate', label: 'Late ship date', kind: 'date' },
  { name: 'status', label: 'Order status', choices: ['DRAFT', 'OPEN', 'CANCELLED', 'SPLIT'] },
  { name: 'eligibility', label: 'Wave eligibility', choices: ['ELIGIBLE', 'BLOCKED', 'UNEVALUATED'] },
  { name: 'sort', label: 'Sort by', choices: ['priority', 'requested', 'late', 'code', 'recent'] },
]

type Selection = { order_count: number; quantities: { base_uom: string; remaining_quantity: string; backordered_quantity: string }[] }
type Evaluation = {
  order_id: string; eligible: boolean; planning_date: string; policy_revision: string
  checks: { code: string; detail: string; severity: 'BLOCK' | 'WARNING'; lineId: string | null }[]
  lines: { line_id: string; item_code: string; base_uom: string; evaluated_quantity: string; coverable_quantity: string }[]
}
const caption = (value: string) => value.toLowerCase().replaceAll('_', ' ').replace(/^\w/, c => c.toUpperCase())
const error = (failure: unknown) => failure instanceof Error ? failure.message : 'Could not complete the request.'
const json = (orderIds: string[], signal?: AbortSignal): RequestInit =>
  ({ method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({orderIds}), signal })

function PlannerFilter({ filter, root, value }: { filter: Filter; root: string; value: string }) {
  const lookup = useData<Page<Row>>(filter.resource ? root + '/' + filter.resource + '?size=100' : '')
  return <label>{filter.label}
    {filter.choices ? <select name={filter.name} defaultValue={value}>
      <option value="">Default</option>{filter.choices.map(code => <option key={code} value={code}>{caption(code)}</option>)}
    </select> : <input name={filter.name} defaultValue={value} maxLength={filter.name === 'q' ? 100 : 60}
      type={filter.kind ?? 'text'} list={filter.resource ? 'outbound-' + filter.name : undefined} />}
    {filter.resource && <datalist id={'outbound-' + filter.name}>
      {lookup?.data?.items.map(row => <option key={String(row.code)} value={String(row.code)}>{String(row.name)}</option>)}
    </datalist>}
  </label>
}

function OutboundPlanner({ warehouse, session, link }: {
  warehouse: Warehouse; session: Session; link: (path: string, id?: string) => string
}) {
  const root = warehouseUrl('outbound', warehouse.tenantId, warehouse.id)
  const [search, setSearch] = useSearchParams()
  const [selected, setSelected] = useState<string[]>([])
  const [selection, setSelection] = useState<{ key: string; data?: Selection; error?: string }>()
  const [evaluation, setEvaluation] = useState<Evaluation[]>()
  const [failure, setFailure] = useState('')
  const [busy, setBusy] = useState(false)
  const [refresh, setRefresh] = useState(0)
  const selectedKey = selected.join(',')
  const requestedPage = Number(search.get('page') ?? 0)
  const page = Number.isSafeInteger(requestedPage) && requestedPage >= 0 ? Math.min(requestedPage, 21_474_836) : 0
  const values = Object.fromEntries(filters.map(filter => [filter.name, search.get(filter.name) ?? '']))
  const query = params({ page, size: 20, ...values })
  const result = useData<Page<Row>>(root + '/orders?' + query, refresh)
  const mayEvaluate = permits(session, 'outbound.evaluate', warehouse.tenantId, warehouse.id)

  useEffect(() => {
    if (!selectedKey) return
    const pending = new AbortController()
    request(root + '/selection-summary', json(selectedKey.split(','), pending.signal))
      .then(response => response.json() as Promise<Selection>)
      .then(data => { if (!pending.signal.aborted) setSelection({ key: selectedKey, data }) })
      .catch(failure => { if (!pending.signal.aborted) setSelection({ key: selectedKey, error: error(failure) }) })
    return () => pending.abort()
  }, [root, selectedKey, refresh])

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const values = new FormData(event.currentTarget)
    const url = new URLSearchParams({ tenant: warehouse.tenantId, warehouse: warehouse.id })
    for (const filter of filters) {
      const value = String(values.get(filter.name) ?? '').trim()
      if (value) url.set(filter.name, value)
    }
    setSearch(url)
  }

  function movePage(index: number) {
    const url = new URLSearchParams(search)
    url.set('page', String(index))
    setSearch(url)
  }

  function toggle(id: string) {
    setSelected(previous => previous.includes(id) ? previous.filter(item => item !== id) : [...previous, id])
  }

  async function evaluate() {
    setFailure('')
    setEvaluation(undefined)
    setBusy(true)
    try {
      const response = await request(root + '/eligibility', json(selected))
      setEvaluation(await response.json() as Evaluation[])
      setRefresh(value => value + 1)
    } catch (failure) { setFailure(error(failure)) }
    finally { setBusy(false) }
  }

  const totals = selection?.key === selectedKey ? selection : undefined
  return <section className="catalog outbound-planner">
    <div className="catalog-heading"><div><h1>Outbound Planner</h1>
      {result?.data && <p className="record-count">{result.data.totalElements} orders</p>}</div></div>
    {permits(session,'wave.read',warehouse.tenantId,warehouse.id) && <p><Link to={'/outbound/waves/planner?'+
      params({tenant:warehouse.tenantId,warehouse:warehouse.id})}>Open Wave Planner</Link></p>}
    <form className="master-filters outbound-filters" onSubmit={submit} key={filters.map(filter => values[filter.name]).join('|')}>
      {filters.map(filter => <PlannerFilter key={filter.name} filter={filter} root={root} value={values[filter.name]} />)}
      <div className="editor-actions"><button type="submit">Apply filters</button>
        <button type="button" onClick={() => setSearch({tenant: warehouse.tenantId, warehouse: warehouse.id})}>Clear filters</button></div>
    </form>
    <div className="editor-actions outbound-selection">
      <span>{selected.length} selected</span>
      <button type="button" disabled={busy || !selected.length} onClick={() => setSelected([])}>Clear selection</button>
      {mayEvaluate && <button type="button" className="primary" disabled={busy || !selected.length} onClick={() => void evaluate()}>
        {busy ? 'Evaluating…' : 'Evaluate selected orders'}
      </button>}
    </div>
    {totals?.error && <p role="alert" className="error-message">{totals.error}</p>}
    {selected.length > 0 && totals?.data && <section aria-label="Selected demand" className="table-panel outbound-summary">
      {totals.data.quantities.map(row => <p key={row.base_uom}>
        {row.remaining_quantity} {row.base_uom} remaining · {row.backordered_quantity} {row.base_uom} backordered
      </p>)}
    </section>}
    {failure && <p role="alert" className="error-message">{failure}</p>}
    {evaluation && <section aria-label="Eligibility results" className="table-panel outbound-summary">
      <h2>Eligibility results</h2>
      {evaluation.map(item => <article key={item.order_id}>
        <h3><Link to={link('order-details', item.order_id)}>Order {item.order_id}</Link> · {item.eligible ? 'Eligible' : 'Blocked'}</h3>
        <p>Warehouse date {item.planning_date} · Policy revision {item.policy_revision}</p>
        {item.checks.length > 0 && <ul>{item.checks.map(check => <li key={check.code + ':' + check.lineId}>
          {caption(check.severity)} · {check.detail}
        </li>)}</ul>}
        {item.lines.length > 0 && <ul>{item.lines.map(line => <li key={line.line_id}>
          {line.item_code} · {line.coverable_quantity} of {line.evaluated_quantity} {line.base_uom} coverable
        </li>)}</ul>}
      </article>)}
    </section>}
    {result?.error ? <p role="alert" className="state-panel">{result.error}</p>
      : !result?.data ? <p role="status" className="state-panel">Loading orders…</p>
      : <section className="table-panel" aria-label="Planner orders">
        {result.data.items.length === 0 ? <p className="state-panel">No orders match these filters.</p>
          : <div className="table-scroll"><table><thead><tr>
            <th scope="col">Select</th><th scope="col">Order</th><th scope="col">Type</th><th scope="col">Route</th>
            <th scope="col">Destination</th><th scope="col">Event</th><th scope="col">Priority</th><th scope="col">Requested ship</th>
            <th scope="col">Late ship</th><th scope="col">Status</th><th scope="col">Eligibility</th>
          </tr></thead><tbody>{result.data.items.map(row => {
            const id = String(row.id)
            const checked = selected.includes(id)
            return <tr key={id}>
              <td><input type="checkbox" aria-label={'Select order ' + row.code} checked={checked}
                disabled={busy || !checked && selected.length >= 100} onChange={() => toggle(id)} /></td>
              <td><Link to={link('order-details', id)}>{row.code}</Link></td><td>{row.order_type}</td>
              <td>{row.route_code ?? '—'}</td><td>{row.destination_code ?? '—'}</td><td>{row.event_code ?? '—'}</td>
              <td>{row.priority}</td><td>{row.requested_ship_date}</td><td>{row.late_ship_date}</td>
              <td>{row.status}</td><td>{row.eligibility}</td>
            </tr>
          })}</tbody></table></div>}
        {(page > 0 || result.data.totalElements > result.data.size) && <nav className="pagination" aria-label="Planner pagination">
          <button type="button" disabled={page === 0} onClick={() => movePage(page - 1)}>Previous</button>
          <span>Page {page + 1}</span>
          <button type="button" disabled={(page + 1) * result.data.size >= result.data.totalElements} onClick={() => movePage(page + 1)}>Next</button>
        </nav>}
      </section>}
  </section>
}

export function Outbound({ session }: { session: Session }) {
  return <OperationsWorkspace session={session} area="outbound" availableViews={outboundViews} render={({view, warehouse, session, link}) =>
    view.path === 'planner' ? <OutboundPlanner key={warehouse.tenantId + '/' + warehouse.id} warehouse={warehouse}
      session={session} link={link} /> : null} />
}
