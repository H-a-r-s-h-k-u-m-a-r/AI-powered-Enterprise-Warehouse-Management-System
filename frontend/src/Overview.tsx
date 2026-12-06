import { Link, useSearchParams } from 'react-router-dom'
import { permits } from './auth'
import type { Session } from './auth'
import { useResource, type ResultPage, type WarehouseChoice } from './WorkspacePages'
import { Icon, type IconName } from './Ui'

const metrics: { title: string; domain: string; resource: string; view?: string; permission: string; icon: IconName }[] = [
  { title: 'Purchase orders', domain: 'inbound', resource: 'purchase-orders', permission: 'inbound.read', icon: 'inbound' },
  { title: 'Outbound orders', domain: 'outbound', resource: 'orders', permission: 'outbound.read', icon: 'outbound' },
  { title: 'Waves', domain: 'waves', resource: 'waves', view: '/outbound/waves/planner', permission: 'wave.read', icon: 'waves' },
  { title: 'Shipments', domain: 'shipping', resource: 'shipments', permission: 'shipping.read', icon: 'truck' },
]

function Metric({ metric, warehouse }: { metric: typeof metrics[number]; warehouse: WarehouseChoice }) {
  const scope = new URLSearchParams({ tenant: warehouse.tenantId, warehouse: warehouse.id })
  const root = `/api/v1/${metric.domain}/tenants/${warehouse.tenantId}/warehouses/${warehouse.id}`
  const observed = useResource<ResultPage<unknown>>(`${root}/${metric.resource}?size=1`)
  return <article className="overview-metric">
    <span className="feature-icon"><Icon name={metric.icon} size={20} /></span>
    <h2>{metric.title}</h2>
    {observed?.data ? <strong>{observed.data.totalElements.toLocaleString()}</strong>
      : <p className="metric-state" role={observed?.error ? 'alert' : 'status'}>
        {observed?.error ? 'Count unavailable' : 'Loading count…'}</p>}
    <Link to={(metric.view ?? '/' + metric.domain + '/' + metric.resource) + '?' + scope}>
      View records<Icon name="arrow" size={14} />
    </Link>
  </article>
}

export function Overview({ session }: { session: Session }) {
  const available = useResource<ResultPage<WarehouseChoice>>('/api/v1/me/warehouses?size=50')
  const [params, setParams] = useSearchParams()
  const warehouses = available?.data?.items ?? []
  const selected = warehouses.find(warehouse => warehouse.id === params.get('warehouse')) ?? warehouses[0]
  const visible = selected ? metrics.filter(metric => permits(session, metric.permission, selected.tenantId, selected.id)) : []

  return <main className="overview">
    <header className="catalog-heading"><div><h1>Warehouse overview</h1>
      <p className="record-count">Operational totals for the selected warehouse.</p></div></header>
    {warehouses.length > 0 && <div className="master-scope">
      <label htmlFor="overview-warehouse">Warehouse</label>
      <select id="overview-warehouse" value={selected?.id ?? ''}
        onChange={event => setParams({ warehouse: event.target.value })}>
        {warehouses.map(warehouse => <option key={warehouse.id} value={warehouse.id}>
          {warehouse.tenantName} · {warehouse.name} ({warehouse.code})
        </option>)}
      </select>
      <Link to="/warehouses">Browse warehouses<Icon name="arrow" size={14} /></Link>
    </div>}
    {!available && <p className="state-panel" role="status">Loading warehouses…</p>}
    {available?.error && <p className="error-message" role="alert">{available.error}</p>}
    {available?.data && !selected && <p className="state-panel">No warehouse is available to this account.</p>}
    {selected && visible.length === 0 && <p className="state-panel">No operational summaries are available for this warehouse.</p>}
    {selected && visible.length > 0 && <div className="overview-grid">
      {visible.map(metric => <Metric key={metric.domain + '/' + selected.id} metric={metric} warehouse={selected} />)}
    </div>}
  </main>
}
