import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request } from './catalog'
import { ScopePicker, useScope } from './Copilot'
import type { Warehouse } from './Inbound'

type Candidate = {action: string; evidenceId: string; targetId: string; targetVersion: string; risk: string}
type RequestRow = {id: string; incident_id: string; investigation_id: string; requester_id: string; status: string;
  revision: number; version: string; next_step: number}
type Step = {sequence: number; action: string; target_id: string; evidence_id: string; target_version: string;
  policy_revision: number; before: Record<string, unknown>}
type Catalogue = {code: string; domain: string; risk: string; policyRevision: number; available: boolean; approvalSeconds: number;
  approval: string; economicEffect: string; verification: string; compensation: string; preconditions: string[]}
type Details = {request: RequestRow; plan: {rationale: string; risk: number; digest: string}; steps: Step[];
  approval: {actor_id: string; reason: string; expires_at: string} | null;
  results: {sequence: number; result: Record<string, unknown>}[]; verification: {id: string; sequence: number; outcome: string; after: unknown}[]}
type History = {history: {id: string; revision: number; action: string; actor_id: string; recorded_at: string; correlation_id: string; detail: unknown}[];
  attempts: {id: string; sequence: number; executor_id: string; started_at: string}[]}
type Suggestion = {status: string; id?: string; candidate?: Candidate; model?: string; latencyMs?: number}

const label = (text: string) => text.replaceAll('_', ' ').toLowerCase().replace(/^./, first=>first.toUpperCase())
const id = (value: string | null) => value && /^[1-9]\d{0,17}$/.test(value) ? value : ''
const states = ['DRAFT','SUBMITTED','APPROVED','REJECTED','REVISION_REQUIRED','CANCELLED','REVOKED','EXPIRED',
  'RUNNING','EXECUTED','FAILED','PARTIAL','OUTCOME_UNKNOWN','VERIFIED','UNRESOLVED','INSUFFICIENT_EVIDENCE']
const risks = ['','Low','Moderate','High','Critical','Prohibited']

async function write<T>(path: string, body?: object, version?: string|number, method = 'POST'): Promise<T> {
  const response = await request(path, {method, headers: {
    ...(body ? {'Content-Type': 'application/json'} : {}),
    ...(version === undefined ? {} : {'If-Match': '"' + version + '"'}),
  }, body: body ? JSON.stringify(body) : undefined})
  return response.json()
}

export function Recovery({session}: {session: Session}) {
  const scope=useScope(session,['recovery.read','support.read'],true,'recovery')
  const {search, pathname}=useLocation()
  const params=new URLSearchParams(search)
  const warehouse=scope.warehouse
  const matches=params.get('tenant')===warehouse?.tenantId && params.get('warehouse')===warehouse?.id
  const record=matches?id(params.get('record')):''
  const incident=matches?id(params.get('incident')):''
  const investigation=matches?id(params.get('run')):''
  return <main className="sql-workbench" data-navigation-id={pathname.endsWith('/approvals')?'RECOVERY_APPROVALS':'RECOVERY_CONTROL_CENTER'}>
    <div className="sql-heading"><h1>Recovery Control Center</h1></div>
    <ScopePicker scope={scope} label="Recovery warehouse"/>
    {warehouse && <RecoveryWorkspace key={[warehouse.id,record,incident,investigation,pathname].join(':')} warehouse={warehouse}
      session={session} record={record} incident={incident} investigation={investigation} approvals={pathname.endsWith('/approvals')}/>}
  </main>
}

function RecoveryWorkspace({warehouse,session,record,incident,investigation,approvals}: {
  warehouse:Warehouse; session:Session; record:string; incident:string; investigation:string; approvals:boolean
}) {
  const base='/api/v1/recovery/tenants/'+warehouse.tenantId+'/warehouses/'+warehouse.id
  const path=base+'/requests'+(record?'/'+record:'')
  const suffix='?tenant='+warehouse.tenantId+'&warehouse='+warehouse.id
  const can=(permission: string)=>permits(session,permission,warehouse.tenantId,warehouse.id)
  const canCreate=can('recovery.create')
  const canAudit=can('recovery.audit')
  const requests=base+'/requests'
  const navigate=useNavigate()
  const [status,setStatus]=useState(approvals?'SUBMITTED':'')
  const [page,setPage]=useState(0)
  const [list,setList]=useState<{items:RequestRow[];totalElements:number}>()
  const [catalogue,setCatalogue]=useState<Catalogue[]>()
  const [details,setDetails]=useState<Details>()
  const [history,setHistory]=useState<History>()
  const [candidates,setCandidates]=useState<Candidate[]>([])
  const [selection,setSelection]=useState<Candidate[]>([])
  const [suggestion,setSuggestion]=useState<Suggestion>()
  const [note,setNote]=useState('')
  const [confirmed,setConfirmed]=useState(false)
  const [epoch,setEpoch]=useState(0)
  const [busy,setBusy]=useState(false)
  const [error,setError]=useState('')
  const [message,setMessage]=useState('')
  const running=details?.request
  const editing=Boolean(running && running.requester_id===session.id && running.next_step===1 && details?.results.length===0 &&
    ['DRAFT','REVISION_REQUIRED','SUBMITTED','APPROVED','REJECTED','REVOKED','EXPIRED','FAILED'].includes(running.status))
  const incidentId=running?.incident_id || incident
  const runId=running?.investigation_id || investigation

  useEffect(()=>{
    const ctrl=new AbortController()
    const fail=(exception:unknown)=>{if(!ctrl.signal.aborted)setError(exception instanceof Error?exception.message:'Recovery request failed.')}
    read<Catalogue[]>(base+'/catalogue',ctrl.signal).then(setCatalogue).catch(fail)
    if (!record) {
      read<{items:RequestRow[];totalElements:number}>(requests+'?size=20&page='+page+'&status='+status+
        (incident?'&incident='+incident:''),ctrl.signal).then(setList).catch(fail)
    } else {
      read<Details>(path,ctrl.signal).then(setDetails).catch(fail)
      if (canAudit) read<History>(path+'/audit',ctrl.signal).then(setHistory).catch(fail)
    }
    return ()=>ctrl.abort()
  },[base,path,requests,record,status,incident,page,canAudit,epoch])

  useEffect(()=>{
    if (!canCreate || !incidentId || !runId || (record && !editing)) return
    const ctrl=new AbortController()
    read<Candidate[]>(base+'/candidates?incident='+incidentId+'&investigation='+runId,ctrl.signal).then(setCandidates)
      .catch(exception=>{if(!ctrl.signal.aborted)setError(exception instanceof Error?exception.message:'Candidate lookup failed.')})
    return ()=>ctrl.abort()
  },[base,incidentId,runId,canCreate,record,editing,epoch])

  async function run(operation: ()=>Promise<void>) {
    setBusy(true); setError(''); setMessage('')
    try {await operation();setEpoch(value=>value+1);setConfirmed(false)}
    catch (exception) {setError(exception instanceof Error?exception.message:'Recovery request failed.');setEpoch(value=>value+1)}
    finally {setBusy(false)}
  }

  const decision=(decision: string)=>void run(async()=>{
    if(!running) return
    const result=await write<RequestRow>(path+'/decision',{decision,reason:note},running.version)
    setMessage(label(result.status))
    setNote('')
  })
  const allowed=(permission: string, ...current: string[]) => running && can(permission) && current.includes(running.status)
  const reasonEntered=note.trim().length>0
  return <>
    <nav className="sql-actions" aria-label="Recovery navigation">
      <Link to={'/support'+suffix+(incidentId?'&record='+incidentId:'')}>AI Support Engineer</Link>
      <Link to={'/support/recovery'+suffix}>Requests</Link>
      {can('recovery.approve') && <Link to={'/support/recovery/approvals'+suffix}>Pending approvals</Link>}
    </nav>
    {error && <p className="error-message" role="alert">{error}</p>}
    {message && <p role="status">{message}</p>}
    {!record && <section className="sql-panel">
      <h2>{approvals?'Pending approvals':'Recovery requests'}</h2>
      <label>Request status<select value={status} onChange={event=>{setStatus(event.target.value);setPage(0)}}>
        <option value="">All statuses</option>{states.map(state=><option key={state} value={state}>{label(state)}</option>)}
      </select></label>
      {list && list.items.length===0 && <p>No recovery requests for this filter.</p>}
      <ul>{list?.items.map(item=><li key={item.id}><Link to={'/support/recovery'+suffix+'&record='+item.id}>
        Request #{item.id} · Incident #{item.incident_id} · {label(item.status)}</Link></li>)}</ul>
      <div className="sql-actions"><button disabled={page===0} onClick={()=>setPage(page-1)}>Previous page</button>
        <button disabled={!list || (page+1)*20>=list.totalElements} onClick={()=>setPage(page+1)}>Next page</button></div>
    </section>}
    {details && running && <section className="sql-panel">
      <h2>Request #{record}</h2>
      <p><strong>{label(running.status)}</strong> · Revision {running.revision} · {risks[details.plan.risk]} risk · Next step {running.next_step}</p>
      <p>{details.plan.rationale}</p>
      <details><summary>Plan digest</summary><code>{details.plan.digest}</code></details>
      <ol>{details.steps.map(step=>{
        const action=catalogue?.find(item=>item.code===step.action)
        return <li key={step.sequence}><h3>{label(step.action)}</h3>
          <p>Target #{step.target_id} · Version {step.target_version} · Policy revision {step.policy_revision}</p>
          <Link to={'/support'+suffix+'&record='+running.incident_id+'#support-evidence-'+step.evidence_id}>Evidence #{step.evidence_id}</Link>
          <p>{action?.economicEffect}</p><p>{action?.verification}</p>
          <details><summary>Approved preconditions and before evidence</summary><pre>{JSON.stringify(step.before,null,2)}</pre></details>
        </li>
      })}</ol>
      {details.approval && <p>Approved by user #{details.approval.actor_id}. {details.approval.reason} Expires {new Date(details.approval.expires_at).toLocaleString()}.</p>}
      {running.status==='OUTCOME_UNKNOWN' && <p role="status">Reconcile this attempt before preparing a fresh approval. Escalate an inconclusive result.</p>}
      {running.status==='PARTIAL' && <p>Some steps committed. Review their receipts before requesting new work.</p>}
      <label>Decision or revision reason<input value={note} maxLength={280} onChange={event=>setNote(event.target.value)}/></label>
      <div className="sql-actions">
        {running.requester_id===session.id && allowed('recovery.create','DRAFT') && <button disabled={busy||!reasonEntered} onClick={()=>decision('SUBMIT')}>Submit for approval</button>}
        {(details.plan.risk<3 || running.requester_id!==session.id) && allowed('recovery.approve','SUBMITTED') &&
          <button disabled={busy||!reasonEntered} onClick={()=>decision('APPROVE')}>Approve revision</button>}
        {allowed('recovery.reject','SUBMITTED') && <button disabled={busy||!reasonEntered} onClick={()=>decision('REJECT')}>Reject plan</button>}
        {allowed('recovery.reject','SUBMITTED','APPROVED') && running.next_step===1 && <button disabled={busy||!reasonEntered} onClick={()=>decision('REQUEST_REVISION')}>Request revision</button>}
        {allowed('recovery.cancel','APPROVED') && running.next_step===1 && <button disabled={busy||!reasonEntered} onClick={()=>decision('REVOKE')}>Revoke approval</button>}
        {allowed('recovery.verify','APPROVED') && details.approval && Date.parse(details.approval.expires_at)<=Date.now() &&
          <button disabled={busy||!reasonEntered} onClick={()=>decision('EXPIRE')}>Record expiry</button>}
        {allowed('recovery.cancel','DRAFT','SUBMITTED','APPROVED') && <button disabled={busy||!reasonEntered} onClick={()=>decision('CANCEL')}>Cancel recovery</button>}
        {allowed('recovery.verify','OUTCOME_UNKNOWN','RUNNING') && <button disabled={busy} onClick={()=>void run(async()=>{
          const result=await write<RequestRow>(path+'/reconcile');setMessage(label(result.status))
        })}>Reconcile outcome</button>}
        {allowed('recovery.verify','EXECUTED','FAILED','PARTIAL','INSUFFICIENT_EVIDENCE','UNRESOLVED','VERIFIED') && details.results.length>0 &&
          <button disabled={busy} onClick={()=>void run(async()=>{const result=await write<RequestRow>(path+'/verify');setMessage(label(result.status))})}>Record verification</button>}
      </div>
      {allowed('recovery.execute','APPROVED') && <div>
        <label><input type="checkbox" checked={confirmed} onChange={event=>setConfirmed(event.target.checked)}/>Confirm revision {running.revision}, step {running.next_step}</label>
        <button disabled={busy||!confirmed} onClick={()=>void run(async()=>{
          const receipt=await write<{status:string}>(path+'/execute',{revision:running.revision,sequence:running.next_step,confirmed})
          setMessage(label(receipt.status))
        })}>Execute approved step</button>
      </div>}
      {details.results.map(result=><details key={result.sequence}><summary>Step {result.sequence} receipt and after evidence</summary>
        <pre>{JSON.stringify(result.result,null,2)}</pre></details>)}
      {details.verification.map(item=><details key={item.id}><summary>Step {item.sequence} verification · {label(item.outcome)}</summary>
        <pre>{JSON.stringify(item.after,null,2)}</pre></details>)}
    </section>}
    {canCreate && incidentId && runId && (!record || editing) && <section className="sql-panel">
      <h2>{record?'Prepare a new revision':'Prepare recovery plan'}</h2>
      <p>Incident #{incidentId} · Investigation #{runId}</p>
      {!record && <label>Plan reason<input value={note} maxLength={280} onChange={event=>setNote(event.target.value)}/></label>}
      {candidates.length===0 && <p>No eligible actions were found for this investigation.</p>}
      {candidates.map(item=><label key={item.action+':'+item.evidenceId}>
        <input type="checkbox" checked={selection.some(step=>step.action===item.action&&step.evidenceId===item.evidenceId)}
          onChange={event=>setSelection(event.target.checked?[...selection,item].slice(0,3):
            selection.filter(step=>step.action!==item.action||step.evidenceId!==item.evidenceId))}/>
        {label(item.action)} · Target #{item.targetId} · Evidence #{item.evidenceId} · {label(item.risk)} risk
      </label>)}
      {selection.length>0 && <ol>{selection.map(item=><li key={item.evidenceId+item.action}>{label(item.action)} · Target #{item.targetId}</li>)}</ol>}
      {suggestion && <p role="status">{label(suggestion.status)}{suggestion.model?' · '+suggestion.model:''}</p>}
      <div className="sql-actions">
        <button disabled={busy||!candidates.length} onClick={()=>void run(async()=>{
          const result=await write<Suggestion>(base+'/suggestions',{incidentId,investigationId:runId})
          setSuggestion(result)
          if(result.candidate)setSelection([result.candidate])
        })}>Suggest from evidence</button>
        <button disabled={busy||!reasonEntered||!selection.length} onClick={()=>void run(async()=>{
          const suggested=selection.some(step=>step.action===suggestion?.candidate?.action&&step.evidenceId===suggestion.candidate.evidenceId)
          const draft={reason:note,steps:selection.map(step=>({action:step.action,evidenceId:step.evidenceId})),
            ...(suggested?{suggestionId:suggestion?.id}:{})}
          const result=record?await write<RequestRow>(path,draft,running?.version,'PUT'):
            await write<RequestRow>(requests,{incidentId,investigationId:runId,draft})
          setMessage(record?'Revision saved':'Draft saved');setSelection([]);setNote('')
          navigate('/support/recovery'+suffix+'&record='+result.id)
        })}>{record?'Save new revision':'Save recovery draft'}</button>
      </div>
    </section>}
    {history && <section className="sql-panel"><h2>Recovery audit history</h2>
      <ul>{history.attempts.map(attempt=><li key={attempt.id}>Step {attempt.sequence} · User #{attempt.executor_id} · {attempt.id}</li>)}</ul>
      {history.history.map(event=><details key={event.id}><summary>{label(event.action)} · Revision {event.revision} · User #{event.actor_id}</summary>
        <p>{new Date(event.recorded_at).toLocaleString()} · {event.correlation_id}</p><pre>{JSON.stringify(event.detail,null,2)}</pre></details>)}
    </section>}
    <section className="sql-panel"><h2>Recovery action catalogue</h2>
      {catalogue?.map(action=><details key={action.code}><summary>{label(action.code)} · {label(action.risk)} risk</summary>
        <p>{action.domain} · Policy revision {action.policyRevision} · Approval expires after {action.approvalSeconds} seconds</p>
        <p>{action.approval}. {action.economicEffect}</p><p>Eligible states: {action.preconditions.map(label).join(', ')}</p>
        <p>{action.verification}</p><p>{action.compensation}</p>
        {can('recovery.policy') && <form key={action.policyRevision} onSubmit={event=>{
          event.preventDefault()
          const fields=new FormData(event.currentTarget)
          void run(async()=>{
            await write(base+'/policies/'+action.code,{risk:Number(fields.get('risk')),approvalSeconds:Number(fields.get('seconds')),
              reason:fields.get('reason')},action.policyRevision,'PUT')
            setMessage('Policy revision published')
          })
        }}>
          <label>Policy risk<select name="risk" defaultValue={risks.findIndex(risk=>risk.toUpperCase()===action.risk)}>
            {risks.slice(1).map((risk,index)=><option key={risk} value={index+1}>{risk}</option>)}
          </select></label>
          <label>Approval lifetime in seconds<input type="number" name="seconds" min={30} max={1800} defaultValue={action.approvalSeconds} required/></label>
          <label>Policy change reason<input name="reason" maxLength={280} required/></label>
          <button disabled={busy}>Publish recovery policy</button>
        </form>}
      </details>)}
    </section>
  </>
}
