import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'
import { permits } from './auth'
import type { Session } from './auth'
import { request } from './catalog'
import { OperationsWorkspace, params, useData, warehouseUrl } from './Inbound'
import type { Page, Warehouse } from './Inbound'
import type { Row } from './inboundViews'
import { waveViews } from './waveViews'

export const wavePlannerNavigationId = 'OUTBOUND_WAVE_PLANNER'
const prefix = '/outbound/waves'
const filters = [
  { name:'q',label:'Search orders',type:'search' },
  { name:'orderType',label:'Order type',type:'text' },
  { name:'route',label:'Route',type:'text' },
  { name:'destination',label:'Destination',type:'text' },
  { name:'eventCode',label:'Event code',type:'text' },
  { name:'priority',label:'Order priority',type:'text' },
  { name:'requestedShipDate',label:'Requested ship date',type:'date' },
  { name:'lateShipDate',label:'Late ship date',type:'date' },
  { name:'eligibility',label:'Wave eligibility',type:'select' },
]
type DemandSummary = {
  order_count:number
  quantities:{item_code:string;base_uom:string;quantity:string}[]
}
type Destination = (path:string,id?:string)=>string

function Picker({ values, id, label, optional = false }: { values?: Page<Row>; id:string; label:string; optional?:boolean }) {
  return <label>{label}<select name={id} required={!optional} defaultValue="">
    <option value="">{optional?'None':'Select '+label.toLowerCase()}</option>
    {values?.items.map(row => <option key={String(row.id)} value={String(row.id)}>{row.code} · revision {row.revision}</option>)}
  </select></label>
}

function Planner({ warehouse, session, link }: { warehouse:Warehouse; session:Session; link:Destination }) {
  const root=warehouseUrl('waves',warehouse.tenantId,warehouse.id)
  const [url,setUrl]=useSearchParams()
  const navigate=useNavigate()
  const [selected,setSelected]=useState<string[]>([])
  const [summary,setSummary]=useState<{key:string;data?:DemandSummary;error?:string}>()
  const [creating,setCreating]=useState(false)
  const [useTemplate,setUseTemplate]=useState(false)
  const [key,setKey]=useState(()=>crypto.randomUUID())
  const [failure,setFailure]=useState('')
  const selectedKey=selected.join(',')
  const requestedPage=Number(url.get('page')??0)
  const page=Number.isSafeInteger(requestedPage)&&requestedPage>=0?Math.min(requestedPage,21_474_836):0
  const options=Object.fromEntries(filters.map(filter=>[filter.name,url.get(filter.name)??'']))
  const result=useData<Page<Row>>(root+'/eligible-orders?'+params({page,size:20,...options}))
  const canCreate=permits(session,'wave.create',warehouse.tenantId,warehouse.id)
  const strategies=useData<Page<Row>>(creating&&!useTemplate?root+'/strategies?size=100':'')
  const policies=useData<Page<Row>>(creating&&!useTemplate?root+'/policies?size=100':'')
  const templates=useData<Page<Row>>(creating&&useTemplate?root+'/templates?size=100':'')
  const error=(fail:unknown)=>fail instanceof Error?fail.message:'The operation failed.'

  useEffect(()=>{
    if (!selectedKey) return
    const pending=new AbortController()
    request(root+'/selection-summary',{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({orderIds:selectedKey.split(',')}),signal:pending.signal})
      .then(response=>response.json() as Promise<DemandSummary>)
      .then(data=>{if(!pending.signal.aborted)setSummary({key:selectedKey,data})})
      .catch(failure=>{if(!pending.signal.aborted)setSummary({key:selectedKey,error:error(failure)})})
    return ()=>pending.abort()
  },[selectedKey,root])

  function apply(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data=new FormData(event.currentTarget)
    const next=new URLSearchParams({tenant:warehouse.tenantId,warehouse:warehouse.id})
    for(const filter of filters){
      const value=String(data.get(filter.name)??'').trim()
      if(value)next.set(filter.name,value)
    }
    setUrl(next)
  }

  function movePage(page:number) {
    const next=new URLSearchParams(url)
    next.set('page',String(page))
    setUrl(next)
  }

  const [saving,setSaving]=useState(false)
  async function create(event:FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setSaving(true)
    setFailure('')
    const fields=new FormData(event.currentTarget)
    const configuration=useTemplate?{templateId:fields.get('templateId')}:{strategyId:fields.get('strategyId'),policyId:fields.get('policyId')}
    try {
      const response=await request(root+'/waves',{method:'POST',headers:{'Content-Type':'application/json','Idempotency-Key':key},
        body:JSON.stringify({code:fields.get('code'),notes:fields.get('notes'),...configuration,selection:{orderIds:selected}})})
      const created=await response.json() as Row
      navigate(link('waves',String(created.id)))
    } catch(failure) { setFailure(error(failure)) }
    finally { setSaving(false) }
  }

  const totals=summary?.key===selectedKey?summary:undefined
  return <section className="catalog" data-navigation-id={wavePlannerNavigationId}>
    <div className="catalog-heading"><div><h1>Wave Planner</h1>
      {result?.data&&<p className="record-count">{result.data.totalElements} open orders</p>}</div></div>
    <form className="master-filters outbound-filters" key={filters.map(f=>options[f.name]).join('|')} onSubmit={apply}>
      {filters.map(f=><label key={f.name}>{f.label}{f.type==='select'
        ? <select name={f.name} defaultValue={options[f.name]}><option value="">All</option>
          <option value="ELIGIBLE">Eligible preview</option><option value="BLOCKED">Blocked preview</option>
          <option value="UNEVALUATED">Unevaluated</option></select>
        : <input name={f.name} type={f.type} defaultValue={options[f.name]} maxLength={f.name==='q'?100:60}/>}</label>)}
      <div className="editor-actions"><button type="submit">Apply filters</button>
        <button type="button" onClick={()=>setUrl({tenant:warehouse.tenantId,warehouse:warehouse.id})}>Clear filters</button></div>
    </form>
    <div className="editor-actions outbound-selection">
      <span>{selected.length} orders selected</span>
      <button type="button" disabled={saving||!selected.length} onClick={()=>{setSelected([]);setCreating(false)}}>Clear selection</button>
      {canCreate&&<button type="button" className="primary" disabled={!selected.length||saving} onClick={()=>{
        setCreating(true);setFailure('');setKey(crypto.randomUUID())
      }}>Create wave from selection</button>}
      <Link to={link('waves')}>Wave details</Link>
    </div>
    {totals?.error&&<p className="error-message" role="alert">{totals.error}</p>}
    {selected.length>0&&totals?.data&&<section className="table-panel outbound-summary" aria-label="Selected wave demand">
      {totals.data.quantities.map(row=><p key={row.item_code+':'+row.base_uom}>{row.item_code} · {row.quantity} {row.base_uom}</p>)}
    </section>}
    {creating&&<section className="table-panel master-editor" aria-label="Create wave">
      <h2>Create wave</h2>
      <form onSubmit={create}><fieldset disabled={saving}>
        <div className="master-fields">
          <label>Wave code<input name="code" maxLength={80} required/></label>
          <label>Use a wave template<input type="checkbox" checked={useTemplate} onChange={event=>setUseTemplate(event.target.checked)}/></label>
          {useTemplate?<Picker id="templateId" label="Wave template" values={templates?.data}/>
            : <><Picker id="strategyId" label="Allocation strategy" values={strategies?.data}/>
              <Picker id="policyId" label="Release policy" values={policies?.data}/></>}
          <label>Notes<textarea name="notes" maxLength={500}/></label>
        </div>
        {failure&&<p role="alert" className="error-message">{failure}</p>}
        {(strategies?.error||policies?.error||templates?.error)&&<p role="alert" className="error-message">
          {strategies?.error||policies?.error||templates?.error}</p>}
        <div className="editor-actions"><button type="button" onClick={()=>setCreating(false)}>Back</button>
          <button type="submit" className="primary">{saving?'Saving…':'Save wave'}</button></div>
      </fieldset></form>
    </section>}
    {result?.error?<p role="alert" className="state-panel">{result.error}</p>
      : !result?.data?<p role="status">Loading open orders…</p>
      : <section className="table-panel" aria-label="Wave eligible orders">
        {result.data.items.length===0?<p className="state-panel">No open orders match these filters.</p>
          :<div className="table-scroll"><table><thead><tr>
            {['Select','Order','Type','Route','Destination','Event','Priority','Requested ship','Late ship','Eligibility'].map(title=>
              <th key={title} scope="col">{title}</th>)}
          </tr></thead><tbody>{result.data.items.map(row=>{
            const id=String(row.id), checked=selected.includes(id)
            return <tr key={id}><td><input type="checkbox" checked={checked} aria-label={'Select order '+row.code}
              disabled={saving||!checked&&selected.length>=100} onChange={()=>setSelected(current=>
                current.includes(id)?current.filter(selected=>selected!==id):[...current,id])}/></td>
              <td>{row.code}</td><td>{row.order_type}</td><td>{row.route_code??'—'}</td><td>{row.destination_code??'—'}</td>
              <td>{row.event_code??'—'}</td><td>{row.priority}</td><td>{row.requested_ship_date}</td><td>{row.late_ship_date}</td><td>{row.eligibility}</td>
            </tr>
          })}</tbody></table></div>}
        {(page>0||result.data.totalElements>result.data.size)&&<nav className="pagination" aria-label="Wave planner pages">
          <button disabled={page===0} onClick={()=>movePage(page-1)}>Previous</button><span>Page {page+1}</span>
          <button disabled={(page+1)*result.data.size>=result.data.totalElements} onClick={()=>movePage(page+1)}>Next</button>
        </nav>}
      </section>}
  </section>
}

export function WaveWorkspace({ session }:{session:Session}) {
  return <OperationsWorkspace session={session} area="waves" routePrefix={prefix} availableViews={waveViews}
    render={({view,warehouse,session,link})=>view.path==='planner'
      ? <Planner key={warehouse.tenantId+'/'+warehouse.id} warehouse={warehouse} session={session} link={link}/>:null}/>
}
