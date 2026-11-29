import { useEffect, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request, send } from './catalog'
import { ScopePicker, useScope } from './Copilot'
import type { Warehouse } from './Inbound'

type Category = {code: string; label: string}
type Incident = {id: string; title: string; description?: string; category: string; severity: string; status: string; version: string;
  assignee_id?: string; affected_kind?: string; affected_id?: string; source_reference?: string; updated_at: string}
type Page<T> = {items: T[]; totalElements: number}
type Plan = {id: string; revision: string; status: string; purpose: string; active_step: number; budget_ms: number; correlation_id: string; steps?: Step[]}
type Step = {sequence: number; kind: string; code: string; status: string; permission: string; outcome_code?: string; duration_ms?: number}
type Event = {id: string; kind: string; actor_id: string; correlation_id: string; recorded_at: string; detail: Record<string,unknown>}
type Finding = {id: string; finding_code: string; conclusion: string; basis: string; description: string; provider?: string;
  links: {evidence_id: string; relationship: string}[]}
type Fact = {id: string; source: string; source_reference?: string; observation: string; time_kind: string; occurred_at?: string;
  observed_at: string; correlation_id: string; source_correlation_id?: string; query_history_id?: string; facts: Record<string,unknown>}
type Evidence = {evidence: Fact[]; assessments: Finding[]; partialVisibility: boolean;
  report?: {impact: Record<string,unknown>; resolution?: Record<string,unknown>; verification?: string}}
type Engineer = {id: string; display_name: string}
type Article = {id: string; code: string; kind: string; category: string; revision: number; content: Record<string,unknown>}

const SEVERITIES = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL']
const STATES = ['OPEN','INVESTIGATING','ESCALATED','WAITING_VERIFICATION','RESOLVED','CLOSED']
const ENTITIES = ['ASN','TASK','RECONCILIATION','ORDER','WAVE','SHIPMENT','LOAD','TRAILER_VISIT','JOB_EXECUTION','INTEGRATION_MESSAGE','DELIVERY','AUTOMATION_FINDING']
const label = (code: string) => code.toLowerCase().replaceAll('_',' ')
const message = (error: unknown) => error instanceof Error ? error.message : 'The support request failed.'
const scopeQuery = (warehouse: Warehouse) => '?tenant=' + warehouse.tenantId + '&warehouse=' + warehouse.id
const basePath = (warehouse: Warehouse) => '/api/v1/support/tenants/' + warehouse.tenantId + '/warehouses/' + warehouse.id
const utc = (when: string) => new Date(when).toLocaleString()

async function command<T>(path: string, method: 'POST'|'PUT'|'DELETE', version?: string|number, body?: object): Promise<T> {
  const response = await request(path, {method, headers: {
    ...(version === undefined ? {} : {'If-Match': '"' + version + '"'}),
    ...(body ? {'Content-Type': 'application/json'} : {}),
  }, body: body ? JSON.stringify(body) : undefined})
  return response.status === 204 ? undefined as T : response.json()
}

export function Support({session}: {session: Session}) {
  const scope = useScope(session, ['support.read'], true, 'support')
  const {search, pathname} = useLocation()
  const candidate = new URLSearchParams(search).get('record') ?? ''
  const record = /^[1-9]\d{0,18}$/.test(candidate) ? candidate : ''
  return <main className="sql-workbench" data-navigation-id="AI_SUPPORT_ENGINEER">
    <div className="sql-heading"><div><h1>AI Support Engineer</h1><p>Incidents, evidence and read-only verification</p></div></div>
    <ScopePicker scope={scope} label="Support warehouse" />
    {scope.warehouse && <SupportWorkspace key={scope.warehouse.id} warehouse={scope.warehouse} session={session}
      record={record} articles={pathname.endsWith('/knowledge')} createMode={pathname.endsWith('/new')} />}
  </main>
}

function SupportWorkspace({warehouse,session,record,articles,createMode}: {warehouse: Warehouse; session: Session;
  record: string; articles: boolean; createMode: boolean}) {
  const navigate = useNavigate()
  const base = basePath(warehouse)
  const suffix = scopeQuery(warehouse)
  const path = base + '/incidents/' + record
  const can = (permission: string) => permits(session, permission, warehouse.tenantId, warehouse.id)
  const [categories, setCategories] = useState<Category[]>([])
  const [list, setList] = useState<Page<Incident>>()
  const [query,setQuery] = useState('')
  const [filter,setFilter] = useState({q:'',status:'',category:'',page:0})
  const [incident,setIncident] = useState<Incident>()
  const [timeline,setTimeline] = useState<Event[]>([])
  const [history,setHistory] = useState<Plan[]>([])
  const [plan,setPlan] = useState<Plan>()
  const [evidence,setEvidence] = useState<Evidence>()
  const [engineers,setEngineers] = useState<Engineer[]>([])
  const [error,setError] = useState('')
  const [busy,setBusy] = useState('')
  const [updated,setUpdated] = useState(0)
  const [useModel,setUseModel] = useState(false)
  const mayReadEvidence = can('support.evidence')
  const mayAssign = can('support.assign')

  useEffect(() => {
    const abort = new AbortController()
    read<Category[]>(base + '/categories',abort.signal).then(setCategories).catch(reason => { if(!abort.signal.aborted) setError(message(reason)) })
    if (mayAssign) read<Engineer[]>(base + '/assignees',abort.signal).then(setEngineers).catch(reason => { if(!abort.signal.aborted) setError(message(reason)) })
    return () => abort.abort()
  },[base,mayAssign])

  useEffect(() => {
    if (articles || createMode) return
    const abort = new AbortController()
    const params = new URLSearchParams({ ...filter, page: String(filter.page), size: '20' })
    read<Page<Incident>>(base + '/incidents?' + params,abort.signal).then(setList).catch(reason => { if(!abort.signal.aborted) setError(message(reason)) })
    return () => abort.abort()
  },[base,filter,articles,createMode,updated])

  useEffect(() => {
    setIncident(undefined); setPlan(undefined); setEvidence(undefined); setTimeline([]); setHistory([]); setUseModel(false)
    if (!record || articles || createMode) return
    const abort = new AbortController()
    Promise.all([read<Incident>(path,abort.signal),read<Event[]>(path+'/timeline',abort.signal),read<Plan[]>(path+'/investigations',abort.signal)])
      .then(([detail,events,runs]) => {setIncident(detail);setTimeline(events);setHistory(runs)})
      .catch(reason => {if(!abort.signal.aborted) setError(message(reason))})
    return () => abort.abort()
  },[record,path,articles,createMode])

  async function loadPlan(id: string) {
    const endpoint = path + '/investigations/' + id
    const [current,findings] = await Promise.all([read<Plan>(endpoint),mayReadEvidence ? read<Evidence>(endpoint+'/evidence') : Promise.resolve(undefined)])
    setPlan(current); setEvidence(findings)
  }

  async function refresh() {
    const [detail,events,runs] = await Promise.all([read<Incident>(path),read<Event[]>(path+'/timeline'),read<Plan[]>(path+'/investigations')])
    setIncident(detail); setTimeline(events); setHistory(runs); setUpdated(value=>value+1)
  }

  async function run(labelText: string, action: () => Promise<void>) {
    setBusy(labelText);setError('')
    try { await action() } catch(reason) {setError(message(reason))} finally { setBusy('') }
  }

  const active = plan && ['READY','RUNNING'].includes(plan.status)
  const currentStep = plan?.steps?.find(step=>step.sequence===plan.active_step)
  const canAdvance = plan?.purpose === 'VERIFY' ? can('support.verify') : can('support.investigate')
  const hasActive = history.some(item => ['READY','RUNNING'].includes(item.status))

  return <>
    <nav className="sql-actions" aria-label="Support navigation">
      <Link to={'/support'+suffix}>Incident dashboard</Link>
      {can('support.create') && <Link to={'/support/new'+suffix}>Create incident</Link>}
      <Link to={'/support/knowledge'+suffix}>Known errors and runbooks</Link>
    </nav>
    {error && <p role="alert" className="error-message">{error}</p>}
    {busy && <p role="status">{busy}</p>}
    {articles ? <Articles base={base} categories={categories} can={can} run={run} busy={Boolean(busy)} />
      : createMode ? can('support.create') && <CreateIncident base={base} categories={categories} busy={Boolean(busy)} run={run}
        origin={new URLSearchParams(window.location.search).get('source')==='COPILOT' ? 'COPILOT' : 'MANUAL'}
        onCreated={item=>{setUpdated(value=>value+1);navigate('/support'+suffix+'&record='+item.id)}} />
      : <div className="sql-layout">
        <section aria-label="Incident list" className="sql-explorer">
          <h2>Incidents</h2>
          <form onSubmit={event=>{event.preventDefault();setFilter(value=>({...value,q:query,page:0}))}}>
            <label>Search incident titles<input value={query} maxLength={100} onChange={event=>setQuery(event.target.value)}/></label>
            <label>Incident status filter<select value={filter.status} onChange={event=>setFilter(value=>({...value,status:event.target.value,page:0}))}>
              <option value="">All statuses</option>{STATES.map(item=><option key={item} value={item}>{label(item)}</option>)}
            </select></label>
            <label>Incident category filter<select value={filter.category} onChange={event=>setFilter(value=>({...value,category:event.target.value,page:0}))}>
              <option value="">All categories</option>{categories.map(item=><option key={item.code} value={item.code}>{item.label}</option>)}
            </select></label><button>Search incidents</button>
          </form>
          {list && <p>{list.totalElements} matching incidents</p>}
          <ul>{list?.items.map(item=><li key={item.id}><Link to={'/support'+suffix+'&record='+item.id}>{item.title}</Link>
            <small> · {label(item.severity)} · {label(item.status)}</small></li>)}</ul>
          <div className="sql-actions">
            <button disabled={filter.page===0} onClick={()=>setFilter(value=>({...value,page:value.page-1}))}>Previous page</button>
            <button disabled={!list || (filter.page+1)*20>=list.totalElements} onClick={()=>setFilter(value=>({...value,page:value.page+1}))}>Next page</button>
          </div>
        </section>
        {incident && <div className="sql-content">
          <section className="state-panel" aria-label="Incident details">
            <h2>{incident.title}</h2><p>{label(incident.category)} · {label(incident.severity)} · {label(incident.status)}</p>
            <p>{incident.description}</p>
            {incident.affected_kind && <p>Affected {label(incident.affected_kind)} #{incident.affected_id}</p>}
            {incident.source_reference && <p>Source reference {incident.source_reference}</p>}
            {mayAssign && incident.status!=='CLOSED' && <form key={incident.version} onSubmit={event=>{
              event.preventDefault();const fields=new FormData(event.currentTarget)
              void run('Saving triage',async()=>{await command(path+'/triage','PUT',incident.version,{severity:fields.get('severity'),assigneeId:fields.get('assignee')||null});await refresh()})
            }}>
              <label>Triage severity<select name="severity" defaultValue={incident.severity}>{SEVERITIES.map(level=><option key={level}>{level}</option>)}</select></label>
              <label>Assign engineer<select name="assignee" defaultValue={incident.assignee_id??''}><option value="">Unassigned</option>
                {engineers.map(engineer=><option key={engineer.id} value={engineer.id}>{engineer.display_name}</option>)}</select></label>
              <button disabled={Boolean(busy)}>Save triage</button>
            </form>}
            <StatusActions incident={incident} can={can} busy={Boolean(busy)} onAction={(action,note)=>void run('Updating incident',async()=>{
              await command(path+'/status','POST',incident.version,{action,note});await refresh()
            })}/>
          </section>
          <section aria-label="Investigation planner" className="state-panel"><h2>Investigation planner</h2>
            {!hasActive && mayReadEvidence && ((can('support.investigate') && ['OPEN','ESCALATED','INVESTIGATING'].includes(incident.status)) ||
              (can('support.verify') && incident.status==='WAITING_VERIFICATION')) && <button disabled={Boolean(busy)} onClick={()=>void run('Planning investigation',async()=>{
                const current=await command<Plan>(path+'/investigations?verify='+ (incident.status==='WAITING_VERIFICATION'),'POST',incident.version)
                await refresh();await loadPlan(current.id)
              })}>{incident.status==='WAITING_VERIFICATION'?'Plan verification':'Plan investigation'}</button>}
            <ul>{history.map(item=><li key={item.id}><button disabled={Boolean(busy)} onClick={()=>void run('Loading investigation',()=>loadPlan(item.id))}>
              {label(item.purpose)} revision {item.revision} · {label(item.status)}</button></li>)}</ul>
            {plan && <><h3>Investigation progress</h3><p>{label(plan.status)} · {plan.budget_ms/1000} second budget</p>
              {plan.purpose==='INVESTIGATE' && ['COMPLETE','PARTIAL'].includes(plan.status) && can('recovery.read') && can('recovery.create') &&
                <Link to={'/support/recovery'+suffix+'&incident='+incident.id+'&run='+plan.id}>Prepare recovery plan</Link>}
              <ol>{plan.steps?.map(step=><li key={step.sequence}><strong>{label(step.code)}</strong> · {label(step.status)}
                {step.outcome_code && ' · '+label(step.outcome_code)}{step.duration_ms!==undefined && step.duration_ms!==null && ' · '+step.duration_ms+' ms'}</li>)}</ol>
              {active && canAdvance && mayReadEvidence && <div className="sql-actions">
                {currentStep?.kind==='ASSESS' && <label><input type="checkbox" checked={useModel} onChange={event=>setUseModel(event.target.checked)}/> Request a Gemini interpretation</label>}
                <button disabled={Boolean(busy)} onClick={()=>void run('Running registered check',async()=>{
                  await send(path+'/investigations/'+plan.id+'/advance','POST',{sequence:plan.active_step,useModel:currentStep?.kind==='ASSESS'&&useModel})
                  await refresh();await loadPlan(plan.id)
                })}>Run next check</button>
                <button onClick={()=>void command(path+'/investigations/'+plan.id+'/cancel','POST').then(()=>refresh()).then(()=>loadPlan(plan.id))
                  .catch(reason=>setError(message(reason)))}>Cancel investigation</button>
              </div>}
            </>}
          </section>
          {evidence && plan && <EvidencePanel evidence={evidence} suffix={suffix} onFeedback={(rating,note)=>void run('Saving investigation feedback',async()=>{
            await command(path+'/investigations/'+plan.id+'/feedback','POST',undefined,{rating,note});await refresh()
          })} busy={Boolean(busy)}/>}
          <section aria-label="Incident timeline" className="state-panel"><h2>Correlated timeline</h2>
            <ol>{timeline.map(event=><li key={event.id}><time>{utc(event.recorded_at)}</time> · {label(event.kind)} · actor {event.actor_id}
              {typeof event.detail.body==='string' && <p>{event.detail.body}</p>}
              {typeof event.detail.note==='string' && <p>{event.detail.note}</p>}<small>{event.correlation_id}</small></li>)}</ol>
            {can('support.create') && <form onSubmit={event=>{event.preventDefault();const form=event.currentTarget;const fields=new FormData(form)
              void run('Adding comment',async()=>{await command(path+'/comments','POST',undefined,{body:fields.get('body')});form.reset();await refresh()})}}>
              <label>Engineer comment<textarea required maxLength={800} name="body"/></label><button disabled={Boolean(busy)}>Add comment</button>
            </form>}
          </section>
        </div>}
      </div>}
  </>
}

type Runner = (label: string, callback: ()=>Promise<void>)=>Promise<void>

function CreateIncident({base,categories,busy,run,onCreated,origin}: {base:string;categories:Category[];busy:boolean;run:Runner;
  onCreated:(incident:Incident)=>void;origin:string}) {
  const [source,setSource]=useState(origin)
  const [suggestion,setSuggestion]=useState('')
  const [windowHint,setWindowHint]=useState<{from:string;through:string;timeZone:string}>()
  function submit(event:FormEvent<HTMLFormElement>) {
    event.preventDefault();const fields=new FormData(event.currentTarget)
    void run('Creating incident',async()=>{
      const value=(name:string)=>fields.get(name)||null
      const date=(name:'from'|'through')=>value(name) ? new Date(String(value(name))).toISOString() : windowHint?.[name]??null
      onCreated(await send<Incident>(base+'/incidents','POST',{
        category:value('category'),severity:value('severity'),title:value('title'),description:value('description'),origin:source,
        sourceId:value('sourceId'),sourceCode:value('sourceCode'),affectedType:value('affectedType'),affectedId:value('affectedId'),
        from:date('from'),through:date('through'),
      }))
    })
  }
  return <form className="state-panel" onSubmit={submit}><h2>Create incident</h2>
    <label>Incident title<input name="title" required maxLength={140}/></label>
    <label>Reported symptoms<textarea name="description" required maxLength={1500}/></label>
    <button type="button" disabled={busy} onClick={event=>{
      const form=event.currentTarget.form
      if (!form) return
      const fields=new FormData(form)
      void run('Classifying reported symptoms',async()=>{
        const result=await send<{suggestedCategory?:string;affected?:{type:string;id:string};clarification?:string;
          from?:string;through?:string;timeZone?:string}>(base+'/classification','POST',{symptoms:fields.get('description')})
        const category=form.elements.namedItem('category') as HTMLSelectElement
        const type=form.elements.namedItem('affectedType') as HTMLSelectElement
        const id=form.elements.namedItem('affectedId') as HTMLInputElement
        if (!category.value && result.suggestedCategory) category.value=result.suggestedCategory
        if (!type.value && !id.value && result.affected) {type.value=result.affected.type;id.value=result.affected.id}
        setSuggestion(result.clarification??'Review the suggested incident fields before submitting.')
        setWindowHint(result.from && result.through && result.timeZone ? {from:result.from,through:result.through,timeZone:result.timeZone} : undefined)
      })
    }}>Suggest classification</button>
    {suggestion && <p role="status">{suggestion}</p>}
    {windowHint && <p>Suggested warehouse window {windowHint.from} to {windowHint.through} ({windowHint.timeZone})
      <button type="button" onClick={()=>setWindowHint(undefined)}>Clear suggested window</button></p>}
    <label>Incident category<select required name="category"><option value="">Choose a category</option>
      {categories.map(item=><option key={item.code} value={item.code}>{item.label}</option>)}</select></label>
    <label>Incident severity<select name="severity" defaultValue="MEDIUM">{SEVERITIES.map(level=><option key={level}>{level}</option>)}</select></label>
    <label>Incident source<select value={source} onChange={event=>setSource(event.target.value)}>
      {['MANUAL','COPILOT','ALERT','FINDING','INTEGRATION'].map(item=><option key={item} value={item}>{label(item)}</option>)}</select></label>
    {!['MANUAL','COPILOT'].includes(source) && <label>Source record ID<input name="sourceId" required pattern="[1-9][0-9]{0,18}" inputMode="numeric"/></label>}
    {source==='FINDING' && <label>Finding code<input name="sourceCode" required pattern="[A-Z][A-Z0-9_]{0,63}"/></label>}
    <label>Affected record type<select name="affectedType"><option value="">Unconfirmed</option>{ENTITIES.map(item=><option key={item} value={item}>{label(item)}</option>)}</select></label>
    <label>Affected record ID<input name="affectedId" pattern="[1-9][0-9]{0,18}" inputMode="numeric"/></label>
    <label>Window start (local)<input type="datetime-local" name="from"/></label>
    <label>Window end (local)<input type="datetime-local" name="through"/></label>
    <button disabled={busy || !categories.length}>Submit incident</button>
  </form>
}

function StatusActions({incident,can,busy,onAction}:{incident:Incident;can:(permission:string)=>boolean;busy:boolean;onAction:(action:string,note:string)=>void}) {
  const actions = [
    can('support.assign') && ['OPEN','INVESTIGATING','WAITING_VERIFICATION'].includes(incident.status) && ['ESCALATE','Escalate'],
    can('support.review') && ['INVESTIGATING','ESCALATED'].includes(incident.status) && ['RECORD_MANUAL_RESOLUTION','Record manual resolution'],
    can('support.close') && incident.status==='RESOLVED' && ['CLOSE','Close after verification'],
    can('support.close') && ['RESOLVED','CLOSED'].includes(incident.status) && ['REOPEN','Reopen'],
  ].filter((item):item is string[]=>Array.isArray(item))
  if (!actions.length) return null
  return <form onSubmit={event=>{event.preventDefault();const form=event.currentTarget;const fields=new FormData(form)
    onAction(String(fields.get('action')),String(fields.get('note')));form.reset()}}>
    <label>Incident action<select name="action">{actions.map(([action,title])=><option key={action} value={action}>{title}</option>)}</select></label>
    <label>Action reason<textarea name="note" required maxLength={800}/></label><button disabled={busy}>Apply incident action</button>
  </form>
}

function Values({fields}:{fields:Record<string,unknown>}) {
  return <dl>{Object.entries(fields).filter(([,value])=>value!==null).map(([name,value])=><div key={name}>
    <dt>{name.replaceAll('_',' ').replace(/([A-Z])/g,' $1')}</dt>
    <dd>{Array.isArray(value)?value.map(String).join(' · '):typeof value==='object'?JSON.stringify(value):String(value)}</dd>
  </div>)}</dl>
}

function EvidencePanel({evidence,suffix,onFeedback,busy}:{evidence:Evidence;suffix:string;onFeedback:(rating:string,note:string)=>void;busy:boolean}) {
  return <section className="state-panel" aria-label="Investigation evidence"><h2>Evidence explorer</h2>
    {evidence.partialVisibility && <p>Some evidence requires additional source grants.</p>}
    <ol>{evidence.evidence.map(item=><li key={item.id} id={'support-evidence-'+item.id}>
      <details><summary>#{item.id} {label(item.source)} · {label(item.observation)}</summary>
        <p>{label(item.time_kind)} {utc(item.occurred_at??item.observed_at)} · correlation {item.source_correlation_id??item.correlation_id}</p>
        {item.source_reference && <p>Reference {item.source_reference}</p>}
        {item.query_history_id && <p>Diagnostic query #{item.query_history_id} · <Link to={'/copilot/sql'+suffix}>SQL Workbench</Link></p>}
        {item.source==='KNOWLEDGE_CITATION' && <Link to={'/copilot/knowledge'+suffix}>Knowledge Center</Link>}
        {item.source==='SUPPORT_ARTICLE' && <Link to={'/support/knowledge'+suffix}>Published procedure</Link>}
        <Values fields={item.facts}/>
      </details>
    </li>)}</ol>
    <h3>Root cause and alternatives</h3>
    <ul>{evidence.assessments.map(item=><li key={item.id}>
      <strong>{item.basis==='MODEL'?'AI interpretation':item.conclusion==='UNKNOWN'?'Unknown':'Deterministic finding'} · {label(item.conclusion)}</strong>
      <p>{item.description}</p>{item.provider && <small>{item.provider}</small>}
      <ul>{item.links.map(link=><li key={link.evidence_id}><a href={'#support-evidence-'+link.evidence_id}>Evidence #{link.evidence_id}</a> · {label(link.relationship)}</li>)}</ul>
    </li>)}</ul>
    {evidence.report && <><h3>Business impact</h3><Values fields={evidence.report.impact}/>
      {evidence.report.resolution && <><h3>Review-only resolution plan</h3><Values fields={evidence.report.resolution}/></>}
      {evidence.report.verification && <p>Read-only verification outcome {label(evidence.report.verification)}</p>}</>}
    <FeedbackForm busy={busy} onFeedback={onFeedback}/>
  </section>
}

function FeedbackForm({busy,onFeedback}:{busy:boolean;onFeedback:(rating:string,note:string)=>void}) {
  return <form onSubmit={event=>{event.preventDefault();const form=event.currentTarget;const fields=new FormData(form)
    onFeedback(String(fields.get('rating')),String(fields.get('note')));form.reset()}}>
    <label>Engineer rating<select name="rating"><option>HELPFUL</option><option>UNHELPFUL</option><option>INCORRECT</option></select></label>
    <label>Feedback note<textarea required name="note" maxLength={800}/></label><button disabled={busy}>Submit feedback</button>
  </form>
}

const ARTICLES_FIELDS = [['symptoms','Symptoms'],['prerequisites','Preconditions'],['diagnostics','Diagnostic steps'],
  ['expectedEvidence','Expected evidence'],['resolution','Resolution procedure'],['risks','Risks'],['verification','Verification steps']]

function Articles({base,categories,can,run,busy}:{base:string;categories:Category[];can:(permission:string)=>boolean;run:Runner;busy:boolean}) {
  const [entries,setEntries]=useState<Article[]>([])
  const [query,setQuery]=useState('')
  const [kind,setKind]=useState('')
  const [editing,setEditing]=useState<Article>()
  const mayPublish = can('support.runbook.publish') || can('support.known_error.publish')
  async function reload() {setEntries(await read<Article[]>(base+'/articles?'+new URLSearchParams({q:query,kind})))}
  useEffect(()=>{void run('Loading published procedures',reload)},[base,kind])
  return <section className="state-panel"><h2>Known errors and runbooks</h2>
    <form onSubmit={event=>{event.preventDefault();void run('Searching published procedures',reload)}}>
      <label>Search procedures<input value={query} maxLength={100} onChange={event=>setQuery(event.target.value)}/></label>
      <label>Publication type<select value={kind} onChange={event=>setKind(event.target.value)}><option value="">All</option><option value="KNOWN_ERROR">Known errors</option><option value="RUNBOOK">Runbooks</option></select></label>
      <button disabled={busy}>Search procedures</button>
    </form>
    {entries.map(item=><details key={item.id}><summary>{String(item.content.title)} · {label(item.kind)} · revision {item.revision}</summary>
      <Values fields={item.content}/>
      {can(item.kind==='RUNBOOK'?'support.runbook.publish':'support.known_error.publish')&&<div className="sql-actions">
        <button onClick={()=>setEditing(item)} disabled={busy}>Edit publication</button>
        <button disabled={busy} onClick={()=>void run('Retiring publication',async()=>{await command(base+'/articles/'+item.code,'DELETE',item.revision);await reload()})}>Retire publication</button>
      </div>}
      <FeedbackForm busy={busy} onFeedback={(rating,note)=>void run('Recording publication feedback',async()=>{
        await command(base+'/articles/'+item.code+'/'+item.revision+'/feedback','POST',undefined,{rating,note})
      })}/>
    </details>)}
    {mayPublish&&<form key={editing?.id??'new'} onSubmit={event=>{
      event.preventDefault();const form=event.currentTarget;const data=new FormData(form);const code=String(data.get('code'))
      const fields=Object.fromEntries(ARTICLES_FIELDS.map(([key])=>[key,data.get(key)]))
      void run('Publishing procedure revision',async()=>{
        await command(base+'/articles/'+code,'PUT',editing?.revision??0,{...fields,kind:data.get('kind'),category:data.get('category'),title:data.get('title'),
          permissions:String(data.get('permissions')??'').split(/[, ]+/).filter(Boolean)})
        form.reset();setEditing(undefined);await reload()
      })
    }}><h3>{editing?'Edit publication':'Publish procedure'}</h3>
      <label>Procedure code<input name="code" readOnly={Boolean(editing)} defaultValue={editing?.code} required pattern="[A-Z][A-Z0-9_\-]{0,47}"/></label>
      <label>Procedure type<select name="kind" defaultValue={editing?.kind}>{can('support.known_error.publish')&&<option value="KNOWN_ERROR">Known error</option>}
        {can('support.runbook.publish')&&<option value="RUNBOOK">Runbook</option>}</select></label>
      <label>Procedure category<select name="category" required defaultValue={editing?.category}><option value="">Choose a category</option>
        {categories.map(item=><option value={item.code} key={item.code}>{item.label}</option>)}</select></label>
      <label>Procedure title<input required name="title" maxLength={160} defaultValue={String(editing?.content.title??'')}/></label>
      {ARTICLES_FIELDS.map(([key,title])=><label key={key}>{title}<textarea required name={key} maxLength={key==='resolution'||key==='diagnostics'?1500:800}
        defaultValue={String(editing?.content[key]??'')}/></label>)}
      <label>Required permissions<input name="permissions" defaultValue={Array.isArray(editing?.content.permissions)?editing.content.permissions.join(', '):''}/></label>
      <button disabled={busy}>Publish revision</button>{editing&&<button type="button" onClick={()=>setEditing(undefined)}>Cancel edit</button>}
    </form>}
  </section>
}
