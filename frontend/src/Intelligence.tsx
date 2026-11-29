import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request } from './catalog'
import { ScopePicker, useScope } from './Copilot'
import type { Warehouse } from './Inbound'

type Row = Record<string, unknown>
type Page = {items: Row[]; totalElements: number}
const labels = {
  overview:'Operational risks', datasets:'Demand forecasts', inventory:'Inventory risk', waves:'Wave estimates',
  shipping:'Shipment delay risk', labor:'Labor and optimization', anomalies:'System anomalies',
  models:'Model registry', monitoring:'Model monitoring',
} as const
type View = keyof typeof labels
const metrics: Partial<Record<View, string>> = {inventory:'INVENTORY_RISK',waves:'WAVE_ESTIMATE',
  shipping:'SHIPMENT_RISK',anomalies:'SYSTEM_ANOMALIES'}
const pathFor = (view: View) => view==='overview'?'/intelligence':'/intelligence/'+view
const validId = (value: string | null) => value && /^[1-9]\d{0,17}$/.test(value)?value:''
const title = (value: unknown) => String(value??'Unavailable').replaceAll('_',' ').toLowerCase().replace(/^./,char=>char.toUpperCase())
const shown = (value: unknown) => value==null?'Unavailable':typeof value==='boolean'?(value?'Yes':'No'):String(value)
const rows = (value: unknown): Row[] => Array.isArray(value)?value as Row[]:[]
const object = (value: unknown): Row => value && typeof value==='object'&&!Array.isArray(value)?value as Row:{}

async function write<T>(path: string, input?: object, version?: unknown): Promise<T> {
  const response=await request(path,{method:'POST',headers:{
    ...(input?{'Content-Type':'application/json'}:{}),
    ...(version===undefined?{}:{'If-Match':'"'+String(version)+'"'}),
  },body:input?JSON.stringify(input):undefined})
  return response.json()
}

export function Intelligence({session}: {session:Session}) {
  const scope=useScope(session,['prediction.read'],true,'prediction')
  const {search,pathname}=useLocation()
  const params=new URLSearchParams(search)
  const part=pathname.split('/')[2] as View|undefined
  const view=part&&part in labels?part:'overview'
  const matches=scope.warehouse?.tenantId===params.get('tenant')&&scope.warehouse?.id===params.get('warehouse')
  const record=matches?validId(params.get('record')):''
  return <main className="sql-workbench" data-navigation-id={view==='labor'?'INTELLIGENCE_LABOR':view==='models'?'INTELLIGENCE_MODELS':'AI_INTELLIGENCE'}>
    <div className="sql-heading"><div><h1>AI Intelligence</h1><p>Warehouse planning and review</p></div></div>
    <ScopePicker scope={scope} label="Intelligence warehouse"/>
    {scope.warehouse && <Workspace key={[scope.warehouse.id,view,record].join(':')} warehouse={scope.warehouse} session={session} view={view} record={record}/>}
  </main>
}

function Workspace({warehouse,session,view,record}: {warehouse:Warehouse;session:Session;view:View;record:string}) {
  const base='/api/v1/prediction/tenants/'+warehouse.tenantId+'/warehouses/'+warehouse.id
  const query='?tenant='+warehouse.tenantId+'&warehouse='+warehouse.id
  const href=(next: View,id?:unknown)=>pathFor(next)+query+(id?'&record='+String(id):'')
  const can=(permission: string)=>permits(session,permission,warehouse.tenantId,warehouse.id)
  const navigate=useNavigate()
  const [overview,setOverview]=useState<Page>()
  const [dataset,setDataset]=useState<Row>()
  const [history,setHistory]=useState<Row[]>([])
  const [models,setModels]=useState<Row[]>([])
  const [detail,setDetail]=useState<Row>()
  const [outcome,setOutcome]=useState<Row>()
  const [report,setReport]=useState<Row>()
  const [selected,setSelected]=useState('')
  const [source,setSource]=useState('SYNTHETIC')
  const [series,setSeries]=useState('OPERATIONS')
  const [labor,setLabor]=useState<Row>()
  const [epoch,refresh]=useState(0)
  const [page,setPage]=useState(0)
  const [busy,setBusy]=useState(false)
  const [error,setError]=useState('')
  const [info,setInfo]=useState('')
  const [incident,setIncident]=useState('')
  const [pickerCount,setPickerCount]=useState(1)

  useEffect(()=>{
    const ctrl=new AbortController()
    const fail=(reason: unknown)=>{if(!ctrl.signal.aborted)setError(reason instanceof Error?reason.message:'The request failed.')}
    const get=<T,>(resource:string,save:(value:T)=>void)=>void read<T>(base+resource,ctrl.signal).then(save).catch(fail)
    if(view==='datasets') {
      get<Page>('/datasets?size=15&page='+page,setOverview)
      if(selected) {
        get<Row>('/datasets/'+selected,setDataset)
        get<Row[]>('/datasets/'+selected+'/runs',setHistory)
      }
    } else if (view==='models') {
      get<Row[]>('/model-catalog',setHistory)
      get<Row[]>('/models',setModels)
      if(selected)get<Row>('/models/'+selected,setDetail)
    } else if (view==='monitoring') {
      get<Row>('/monitoring',setDetail)
    } else if (view==='labor') {
      get<Page>('/scenarios',setOverview)
      if(record)get<Row>('/scenarios/'+record,setDetail)
      if(can('prediction.run'))get<Row>('/labor-options',setLabor)
    } else {
      get<Page>('/results?size=15&page='+page+(metrics[view]?'&metric='+metrics[view]:''),setOverview)
      if(record)get<Row>('/results/'+record,setDetail)
    }
    return ()=>ctrl.abort()
  // Permission grants and the selected warehouse are stable for this workspace.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  },[base,epoch,page,record,selected,view])

  async function run(operation:()=>Promise<void>) {
    setBusy(true);setError('');setInfo('')
    try {await operation();refresh(value=>value+1)}
    catch(reason) {setError(reason instanceof Error?reason.message:'The request failed.')}
    finally {setBusy(false)}
  }
  const form=(submit:(fields:FormData)=>Promise<void>)=>(event:FormEvent<HTMLFormElement>)=>{
    event.preventDefault()
    const fields=new FormData(event.currentTarget)
    void run(()=>submit(fields))
  }
  const compute=(resource:string,body?:object)=>run(async()=>{
    const result=await write<Row>(base+resource,body)
    setOutcome(result)
    if(result.id)navigate(href(resource==='/scenarios'?'labor':view,result.id))
    else setInfo(title(result.status))
  })
  const recent=overview?.items??[]
  const more=overview && (page+1)*15<overview.totalElements
  const candidate=detail?.origin==='SYNTHETIC'
  const isForecast=detail?.metric==='DAILY_FORECAST'
  const predictionNotice=(origin:unknown)=>origin==='SYNTHETIC'?<p className="warning-message">Synthetic demonstration data</p>:null
  return <>
    <nav className="sql-actions" aria-label="Intelligence navigation">
      {(Object.keys(labels) as View[]).filter(next=>
        next==='inventory'?['inventory.read','inbound.read','wave.read'].every(can)
         :next==='waves'||next==='labor'?['wave.read','execution.read','inventory.read','outbound.read'].every(can)
         :next==='shipping'?['shipping.read','execution.read','outbound.read','wave.read'].every(can)
         :next==='anomalies'?['console.read','integration.read'].every(can):true
      ).map(next=><Link key={next} to={href(next)} aria-current={next===view?'page':undefined}>{labels[next]}</Link>)}
    </nav>
    {error&&<p className="error-message" role="alert">{error}</p>}
    {info&&<p role="status">{info}</p>}
    <section className="sql-panel">
      <h2>{labels[view]}</h2>
      {view==='datasets' && <>
        {can('prediction.dataset') && <form className="operational-form" onSubmit={form(async fields=>{
          const input={origin:source,series,firstDate:fields.get('first'),lastDate:fields.get('last'),
            ...(source==='SYNTHETIC'?{seed:Number(fields.get('seed'))}:series==='ITEM_DEMAND'?{itemId:fields.get('item')}:{}),
          }
          const saved=await write<Row>(base+'/datasets',input)
          setSelected(String(saved.id));setInfo('Dataset captured')
        })}>
          <label>Dataset origin<select value={source} onChange={event=>setSource(event.target.value)}>
            <option value="SYNTHETIC">Synthetic</option><option value="OPERATIONAL">Operational</option>
          </select></label>
          <label>Dataset series<select value={series} onChange={event=>setSeries(event.target.value)}>
            <option value="OPERATIONS">Operations</option><option value="ORDER_VOLUME">Order volume</option><option value="ITEM_DEMAND">Item demand</option>
          </select></label>
          <label>First business date<input type="date" name="first" required/></label>
          <label>Last business date<input type="date" name="last" required/></label>
          {source==='SYNTHETIC' && <label>Generation seed<input type="number" name="seed" min={0} max={2147483647} required defaultValue={406}/></label>}
          {source==='OPERATIONAL' && series==='ITEM_DEMAND' && <Reference label="Item ID" name="item"/>}
          <button disabled={busy}>Capture dataset</button>
        </form>}
        <label>Dataset<select value={selected} onChange={event=>{setSelected(event.target.value);setDataset(undefined);setOutcome(undefined)}}>
          <option value="">Select a dataset</option>{recent.map(row=><option key={String(row.id)} value={String(row.id)}>
            #{shown(row.id)} · {title(row.origin)} · {title(row.series)} · {shown(row.first_date)} to {shown(row.last_date)}</option>)}
        </select></label>
        {dataset && <>
          {predictionNotice(dataset.origin)}
          <p>{shown(dataset.featureCount)} dates · {shown(dataset.time_zone)} · Feature revision {shown(dataset.feature_revision)}</p>
          <Evidence label="Dataset provenance and recent features" value={{provenance:dataset.provenance,features:dataset.recentFeatures,fingerprint:dataset.fingerprint}}/>
          {can('prediction.run') && <form onSubmit={form(async fields=>{
              const result=await write<Row>(base+'/datasets/'+selected+'/forecast',{series:fields.get('series'),
                horizon:Number(fields.get('horizon')),season:Number(fields.get('season'))})
              setOutcome(result);setInfo(title(result.status))
            })}>
            <label>Forecast series<select name="series">
              {(dataset.series!=='ITEM_DEMAND'||dataset.origin==='SYNTHETIC') && <option value="ORDER_VOLUME">Order volume</option>}
              {(dataset.series==='ITEM_DEMAND'||dataset.origin==='SYNTHETIC') && <option value="ITEM_DEMAND">Item demand</option>}
            </select></label>
            <label>Forecast horizon in days<input type="number" min={1} max={31} name="horizon" defaultValue={7} required/></label>
            <label>Season length in days<input type="number" min={2} max={31} name="season" defaultValue={7} required/></label>
            <button disabled={busy}>Evaluate demand forecast</button>
          </form>}
          {can('prediction.run') && dataset.series==='OPERATIONS' && <button disabled={busy} onClick={()=>void run(async()=>{
            const result=await write<Row>(base+'/datasets/'+selected+'/train-wave')
            setOutcome(result);setInfo(title(result.status))
          })}>Train wave candidate</button>}
          <h3>Training and evaluation runs</h3>
          <ul>{history.map(row=><li key={String(row.id)}><button onClick={()=>void run(async()=>{
            setReport(await read<Row>(base+'/runs/'+shown(row.id)))
          })}>Run #{shown(row.id)} · {title(row.status)}</button></li>)}</ul>
        </>}
      </>}
      {view==='inventory' && can('prediction.run') && <form onSubmit={form(async fields=>compute('/inventory',{
        itemId:fields.get('item'),days:Number(fields.get('days')),agingDays:Number(fields.get('aging')),
        ...(fields.get('forecast')?{forecastId:fields.get('forecast')}:{}),
        ...(fields.get('scenarioDemand')?{scenarioDemand:fields.get('scenarioDemand')}:{}),
      }))}>
        <Reference label="Item ID" name="item"/><Reference label="Operational forecast ID" name="forecast" optional/>
        <label>Scenario demand assumption<input type="number" name="scenarioDemand" step="0.000001" min={0}/></label>
        <label>Horizon days<input type="number" min={1} max={31} name="days" defaultValue={7} required/></label>
        <label>Aging threshold in days<input type="number" min={1} max={3650} name="aging" defaultValue={90} required/></label>
        <button disabled={busy}>Assess inventory risk</button>
      </form>}
      {(view==='waves'||view==='shipping') && can('prediction.run') && <form onSubmit={form(async fields=>{
        await compute((view==='waves'?'/waves/':'/shipments/')+String(fields.get('reference')),{
          workers:Number(fields.get('workers')),unitsPerHour:fields.get('units'),tasksPerHour:fields.get('tasks'),
        })
      })}>
        <Reference label={view==='waves'?'Wave ID':'Shipment ID'} name="reference"/>
        <label>Available workers<input type="number" name="workers" defaultValue={1} min={1} max={100} required/></label>
        <label>Units per worker hour<input type="number" name="units" defaultValue={45} min={0.01} step={0.01} required/></label>
        <label>Tasks per worker hour<input type="number" name="tasks" defaultValue={28} min={0.01} step={0.01} required/></label>
        <button disabled={busy}>Estimate {view==='waves'?'wave completion':'shipment risk'}</button>
      </form>}
      {view==='anomalies' && can('prediction.run') && <form onSubmit={form(async fields=>compute('/anomalies?days='+Number(fields.get('days'))))}>
        <label>Prior closed days<input type="number" name="days" defaultValue={28} min={7} max={90} required/></label>
        <button disabled={busy}>Check operational baselines</button>
      </form>}
      {view==='labor' && labor && <form onSubmit={form(async fields=>{
        const pickers=Array.from({length:pickerCount},(_,offset)=>({id:fields.get('picker'+offset),
          minutes:Number(fields.get('minutes'+offset)),zones:fields.getAll('zone'+offset)}))
        await compute('/scenarios',{waveId:fields.get('wave'),unitsPerHour:fields.get('units'),pickers})
      })}>
        <Reference label="Wave ID" name="wave"/>
        <label>Units per picker hour<input type="number" name="units" defaultValue={45} min={0.01} step={0.01} required/></label>
        {Array.from({length:pickerCount},(_,offset)=><fieldset key={offset}><legend>Picker {offset+1}</legend>
          <label>Authorized picker<select name={'picker'+offset} required><option value="">Select a picker</option>
            {rows(labor.pickers).map(row=><option key={shown(row.id)} value={shown(row.id)}>{shown(row.display_name)}</option>)}
          </select></label>
          <label>Available minutes<input type="number" name={'minutes'+offset} defaultValue={60} min={1} max={1440} required/></label>
          <label>Eligible zones<select name={'zone'+offset} multiple required>{rows(labor.zones).map(row=>
            <option key={shown(row.id)} value={shown(row.id)}>{shown(row.code)} · {shown(row.name)}</option>)}</select></label>
        </fieldset>)}
        <button type="button" disabled={pickerCount>=20||busy} onClick={()=>setPickerCount(count=>count+1)}>Add picker</button>
        {pickerCount>1&&<button type="button" disabled={busy} onClick={()=>setPickerCount(count=>count-1)}>Remove last picker</button>}
        <button disabled={busy}>Compare workload scenario</button>
      </form>}
      {view==='models' && <>
        <Table columns={['code','family','description','revision']} records={history}/>
        <label>Model candidate<select value={selected} onChange={event=>setSelected(event.target.value)}><option value="">Select a revision</option>
          {models.map(row=><option key={shown(row.id)} value={shown(row.id)}>#{shown(row.id)} · {title(row.origin)} · {title(row.state)}</option>)}
        </select></label>
        {detail&&<>
          {predictionNotice(detail.origin)}
          <p>{title(detail.state)} · Version {shown(detail.revision)}</p>
          <p>Artifact checksum <code>{shown(detail.checksum)}</code></p>
          <Table columns={['revision','state','reason','actor_id','created_at']} records={rows(detail.history)}/>
          <Evaluation detail={object(detail.evaluation)}/>
          {can('prediction.model.manage') && detail.state!=='RETIRED' && <form onSubmit={form(async fields=>{
            await write(base+'/models/'+selected+'/decision',{state:fields.get('decision'),reason:fields.get('reason')},detail.revision)
            setInfo('Model decision recorded')
          })}>
            <label>Model decision<select name="decision">
              {detail.state==='CANDIDATE'&&detail.validation_supported===true&&<option value="VALIDATED">Validate</option>}
              {detail.state==='VALIDATED'&&<option value="APPROVED">Approve</option>}
              {detail.state==='APPROVED'&&!candidate&&<option value="ACTIVE">Activate</option>}
              <option value="RETIRED">Retire</option>
            </select></label>
            <label>Decision reason<input name="reason" maxLength={280} required/></label><button disabled={busy}>Save model decision</button>
          </form>}
        </>}
      </>}
      {view==='monitoring' && detail && <>
        <h3>Serving observations</h3><Table columns={['operation','observations','engine_limitations','mean_latency_ms','insufficient','missing_features','total_features']} records={rows(detail.usage)}/>
        <h3>Reported outcomes</h3><Table columns={['model','metric','series','origin','reported_actuals','mae','rmse','wape','heldout_mae','status']} records={rows(detail.reportedOutcomeErrors)}/>
        <h3>Feature distribution review</h3><Table columns={['candidate_id','status','recent_count','prior_count','recent_units','prior_units','recent_tasks','prior_tasks']} records={rows(detail.waveFeatureChange)}/>
        <p>{shown(detail.recommendation)}</p>
      </>}
      {view!=='models'&&view!=='monitoring'&&view!=='datasets' && <>
        <h3>{view==='labor'?'Recent scenarios':'Recent predictions'}</h3>
        <ul>{recent.map(row=><li key={shown(row.id)}><Link to={href(view,row.id)}>
          #{shown(row.id)} · {title(row.metric??row.model)} · {title(row.status)}</Link>
          {row.origin==='SYNTHETIC'?' · Synthetic':''}{row.kind?' · '+title(row.kind):''}</li>)}</ul>
        {!recent.length&&<p>No matching records.</p>}
      </>}
      {overview && view!=='labor' && <div className="sql-actions">
        <button disabled={page===0} onClick={()=>setPage(page-1)}>Previous page</button>
        <button disabled={!more} onClick={()=>setPage(page+1)}>Next page</button>
      </div>}
    </section>
    {outcome&&<section className="sql-panel"><h2>{outcome.provider?'Evidence explanation':'Latest evaluation'}</h2><p role="status">{title(outcome.status)}</p>
      {outcome.description && outcome.provider? <p>{shown(outcome.description)} · {shown(outcome.provider)}</p>:null}
      {outcome.predictionId!=null&&<Link to={href('overview',outcome.predictionId)}>Inspect forecast #{shown(outcome.predictionId)}</Link>}
      {outcome.candidateId!=null&&<Link to={href('models')}>Review the model candidate</Link>}
      <Evaluation detail={outcome}/>
      <Evidence label="Evaluation evidence" value={outcome}/>
    </section>}
    {report&&<section className="sql-panel"><h2>Run #{shown(report.id)}</h2><Evaluation detail={report}/><Evidence label="Run provenance" value={report}/></section>}
    {detail&&record&&view==='labor'&&<section className="sql-panel"><h2>Scenario #{record}</h2>
      <p>{title(detail.status)} · Review only</p>
      <p>Estimated peak workload {shown(detail.makespan_minutes)} minutes. Baseline {shown(detail.baseline_makespan_minutes)} minutes.</p>
      <Table columns={['task','picker','zone','minutes']} records={rows(object(detail.result).recommendations)}/>
      <Table columns={['task','reason']} records={rows(object(detail.result).exclusions)}/>
      <Evidence label="Constraints, baseline and after comparison" value={detail}/>
    </section>}
    {detail&&record&&view!=='labor'&&view!=='models'&&view!=='monitoring'&&view!=='datasets'&&<section className="sql-panel">
      <h2>Prediction #{record}</h2>
      {predictionNotice(object(detail.evidence).origin)}
      <p>{title(object(object(detail.evidence).result).kind??object(object(detail.evidence).result).status)} · {title(detail.model)} · Version {shown(detail.model_revision)}</p>
      {isForecast && <Forecast points={rows(detail.points)}/>}
      {!isForecast && <ResultFacts result={object(object(detail.evidence).result)}/>}
      <Evidence label="Feature snapshot, timestamp and provenance" value={detail.evidence}/>
      {can('prediction.run') && <button disabled={busy} onClick={()=>void run(async()=>{
        setOutcome(await write<Row>(base+'/results/'+record+'/explain'))
      })}>Explain verified evidence</button>}
      {can('support.read')&&can('support.create')&&<button disabled={busy} onClick={()=>void run(async()=>{
        const created=await write<Row>(base+'/results/'+record+'/incident')
        setIncident(shown(created.id));setInfo('Incident opened for investigation')
      })}>Open support incident</button>}
      {incident&&<Link to={'/support'+query+'&record='+incident}>Incident #{incident}</Link>}
      <h3>Feedback and actual outcomes</h3>
      <Table columns={['rating','business_date','expected','actual']} records={rows(detail.feedback)}/>
      {can('prediction.feedback') && <form onSubmit={form(async fields=>{
        const actual=fields.get('actual')
        await write(base+'/results/'+record+'/feedback',{rating:fields.get('rating'),...(actual!==null&&actual!==''?{actual,
          ...(isForecast?{businessDate:fields.get('date')}:{}),}:{}),})
        setInfo('Feedback recorded')
      })}>
        <label>Feedback rating<select name="rating"><option value="USEFUL">Useful</option><option value="INACCURATE">Inaccurate</option><option value="UNVERIFIED">Unverified</option></select></label>
        {isForecast && <label>Actual business date<input type="date" name="date"/></label>}
        {(isForecast||['WAVE_ESTIMATE','SHIPMENT_RISK'].includes(String(detail.metric))) && <label>Actual outcome<input name="actual" type="number" min={0} step={0.000001}/></label>}
        <button disabled={busy}>Record feedback</button>
      </form>}
    </section>}
  </>
}

function Reference({label,name,optional=false}: {label:string;name:string;optional?:boolean}) {
  return <label>{label}<input name={name} inputMode="numeric" pattern="[1-9][0-9]{0,17}" required={!optional}/></label>
}
function Evidence({label,value}: {label:string;value:unknown}) {
  return <details><summary>{label}</summary><pre>{JSON.stringify(value,null,2)}</pre></details>
}
function Table({columns,records}: {columns:string[];records:Row[]}) {
  if(!records.length)return <p>No observations available.</p>
  return <div className="table-scroll"><table><thead><tr>{columns.map(key=><th key={key} scope="col">{title(key)}</th>)}</tr></thead>
    <tbody>{records.map((row,index)=><tr key={String(row.id??index)}>{columns.map(key=><td key={key}>{shown(row[key])}</td>)}</tr>)}</tbody></table></div>
}
function Evaluation({detail}: {detail:Row}) {
  const metrics=rows(detail.metrics)
  const computed=metrics.length?metrics:['validation','test'].flatMap(partition=>
    Object.entries(object(detail[partition])).map(([model,data])=>({model,partition,...object(data)})))
  return <>{detail.model!=null&&<p>Selected model {title(detail.model)}</p>}
    {computed.length>0&&<Table columns={['model','partition','observations','mae','rmse','wape']} records={computed}/>}</>
}
function Forecast({points}: {points:Row[]}) {
  const maximum=Math.max(1,...points.map(point=>Number(point.expected)))
  return <>
    <div aria-hidden="true" className="intelligence-chart">{points.map(point=><span key={shown(point.business_date)}
      style={{'--forecast-value':Math.max(1,Number(point.expected)/maximum*100)+'%'} as React.CSSProperties}
      title={shown(point.business_date)+' · '+shown(point.expected)}/>)}</div>
    <Table columns={['business_date','expected','lower_bound','upper_bound']} records={points}/>
  </>
}
function ResultFacts({result}: {result:Row}) {
  if(Array.isArray(result.results))return <Table columns={['metric','status','observed','median','threshold','samples']} records={rows(result.results)}/>
  return <dl>{Object.entries(result).flatMap(([key,value]):ReactNode[]=>['number','string','boolean'].includes(typeof value)?
    [<dt key={key+'-term'}>{title(key)}</dt>,<dd key={key+'-value'}>{shown(value)}</dd>]:[])}</dl>
}
