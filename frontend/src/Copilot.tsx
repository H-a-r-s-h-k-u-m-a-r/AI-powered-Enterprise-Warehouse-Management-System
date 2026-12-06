import { useEffect, useRef, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request, send } from './catalog'
import type { Warehouse } from './Inbound'
import { Icon } from './Ui'

const routes = {
  '/outbound/waves/planner': ['OUTBOUND_WAVE_PLANNER', 'wave.read'],
  '/outbound/planner': ['OUTBOUND_ORDER_PLANNER', 'outbound.read'],
  '/inventory/details': ['INVENTORY_STOCK', 'inventory.read', true],
  '/inventory/reconciliations': ['INVENTORY_RECONCILIATION', 'inventory.reconcile', true, true],
  '/execution/wave-progress': ['WAVE_EXECUTION_MONITOR', 'execution.read', true, true],
  '/execution/picking': ['EXECUTION_PICKING_WORKBENCH', 'execution.read', false, true],
  '/execution/rf-picking': ['RF_PICKING', 'execution.read', true],
  '/shipping/shipment-details': ['OUTBOUND_SHIPMENT_DETAILS', 'shipping.read', true, true],
  '/shipping/load-details': ['OUTBOUND_LOAD_DETAILS', 'shipping.read', true, true],
  '/shipping/rf-loading': ['RF_LOADING', 'shipping.read', true],
  '/console/executions': ['CONSOLE_EXECUTIONS', 'console.read', true, true],
  '/console/health-results': ['CONSOLE_HEALTH_RESULTS', 'console.health.read', true, true],
  '/console/alerts': ['CONSOLE_ALERTS', 'console.read', true],
  '/console/maintenance': ['CONSOLE_MAINTENANCE', 'console.read', false, true],
  '/integrator/inbound': ['INTEGRATION_INBOUND', 'integration.read', true, true],
  '/integrator/deliveries': ['INTEGRATION_DELIVERIES', 'integration.read', true, true],
  '/copilot/knowledge': ['KNOWLEDGE_CENTER', 'ai.knowledge.read'],
  '/copilot/sql': ['AI_SQL_WORKBENCH', 'ai.sql.read'],
  '/copilot/sql/explorer': ['DATABASE_EXPLORER', 'ai.sql.read'],
  '/support': ['AI_SUPPORT_ENGINEER', 'support.read', true],
  '/support/new': ['SUPPORT_INCIDENT_CREATE', 'support.create'],
  '/support/investigate': ['SUPPORT_INVESTIGATE', 'support.investigate', true],
  '/support/knowledge': ['SUPPORT_KNOWLEDGE', 'support.read'],
  '/support/recovery': ['RECOVERY_CONTROL_CENTER', 'recovery.read', true],
  '/support/recovery/approvals': ['RECOVERY_APPROVALS', 'recovery.approve'],
  '/intelligence': ['AI_INTELLIGENCE', 'prediction.read', true],
  '/intelligence/labor': ['INTELLIGENCE_LABOR', 'prediction.read', true],
  '/intelligence/models': ['INTELLIGENCE_MODELS', 'prediction.read'],
  '/automation': ['AUTOMATION_CONSOLE', 'automation.read'],
  '/automation/exceptions': ['AUTOMATION_EXCEPTIONS', 'automation.diagnose'],
  '/administration/settings': ['ADMINISTRATION_SETTINGS', 'administration.config.read', false, true],
  '/administration/policies': ['ADMINISTRATION_POLICIES', 'administration.config.read'],
  '/administration/health': ['ADMINISTRATION_HEALTH', 'operations.instance.read', false, true],
} as const
type Route = readonly [string, string, boolean?, boolean?]
type ApiPage<T> = { items: T[]; totalElements: number }
type Conversation = { id: string; title: string; version: string }
type Target = { identifier: string; label: string; href: string }
type Evidence = { classification: string; source: string; reference?: string; values: Record<string, string> }
type Reply = {
  requestId: string; correlationId: string; category: string; status: string; message: string; provider: string
  model?: string; errorCode?: string; interpretation?: string; evidence: Evidence[]; navigation?: Target
  proposal?: { operation: string; target: string; permission: string; effect: string; status: string; review: Target }
}
type Message = { id: string; role: 'USER' | 'ASSISTANT'; content: string; reply?: Reply }
type Context = { route?: string; reference?: string; code?: string }
type Model = { allow_external_classification: boolean }

const human = (text: string) => text.toLowerCase().replaceAll('_', ' ').replace(/^./, letter => letter.toUpperCase())
const failure = (error: unknown) => error instanceof Error ? error.message : 'The request could not be completed.'
const scoped = (warehouse: Warehouse) => '/api/v1/copilot/tenants/' + warehouse.tenantId + '/warehouses/' + warehouse.id
const match = (version: string) => ({ 'If-Match': '"' + version + '"' })

export function useScope(session: Session, permissions: string[], enabled = true, area = 'copilot') {
  const location = useLocation()
  const query = new URLSearchParams(location.search)
  const [override, setOverride] = useState('')
  const [choices, setChoices] = useState<Warehouse[]>()
  const [error, setError] = useState('')
  const [search, setSearch] = useState('')
  useEffect(() => {
    if (!enabled) return
    const abort = new AbortController()
    read<ApiPage<Warehouse>>('/api/v1/' + area + '/warehouses?size=50&q=' + encodeURIComponent(search), abort.signal)
      .then(data => { setChoices(data.items); setError('') })
      .catch(error => { if (!abort.signal.aborted) setError(failure(error)) })
    return () => abort.abort()
  }, [enabled, search, area])
  const authorized = choices?.filter(wh => permissions.every(permission => permits(session, permission, wh.tenantId, wh.id))) ?? []
  const page = authorized.find(wh => wh.tenantId === query.get('tenant') && wh.id === query.get('warehouse'))
  return { warehouse: authorized.find(wh => wh.id === override) ?? page ?? authorized[0], authorized, setOverride, error, choices, setSearch }
}

export function ScopePicker({ scope, label = 'Copilot warehouse' }: { scope: ReturnType<typeof useScope>; label?: string }) {
  const [search, setSearch] = useState('')
  return <form className="copilot-scope" onSubmit={event => { event.preventDefault(); scope.setSearch(search) }}>
    <label>{label}
      <select value={scope.warehouse?.id ?? ''} onChange={event => scope.setOverride(event.target.value)}>
        {!scope.warehouse && <option value="">{scope.choices ? 'No authorized warehouses' : 'Loading warehouses'}</option>}
        {scope.authorized.map(wh => <option key={wh.id} value={wh.id}>{wh.name} ({wh.code})</option>)}
      </select>
    </label>
    <label>Find {label}<input type="search" value={search} maxLength={100} onChange={event => setSearch(event.target.value)} /></label>
    <button>Find</button>
    {scope.error && <p role="alert">{scope.error}</p>}
  </form>
}

function SafeLink({ target, warehouse }: { target: Target; warehouse: Warehouse }) {
  const [path, query] = target.href.split('?')
  const known: Route | undefined = routes[path as keyof typeof routes]
  const params = new URLSearchParams(query)
  if (known?.[0] !== target.identifier || params.get('tenant') !== warehouse.tenantId
      || params.get('warehouse') !== warehouse.id) return null
  return <Link to={target.href} data-navigation-id={target.identifier}>{target.label}</Link>
}

export function Copilot({ session }: { session: Session }) {
  const [open, setOpen] = useState(false)
  const trigger = useRef<HTMLButtonElement>(null)
  const close = useRef<HTMLButtonElement>(null)
  const location = useLocation()
  const scope = useScope(session, ['ai.copilot.use', 'ai.conversation.manage'], open)
  const warehouse = scope.warehouse
  const page: Route | undefined = routes[location.pathname as keyof typeof routes]
  const params = new URLSearchParams(location.search)
  const context: Context = {}
  if (page && warehouse && (page[0] === 'ADMINISTRATION_HEALTH'
    ? permits(session, page[1]) : permits(session, page[1], warehouse.tenantId, warehouse.id))
      && (!params.has('warehouse') || (params.get('warehouse') === warehouse.id && params.get('tenant') === warehouse.tenantId))) {
    context.route = page[0]
    const record = params.get('record')
    const code = params.get('route') ?? params.get('q')
    if (page[2] && record && /^[1-9][0-9]{0,17}$/.test(record)) context.reference = record
    if (!['KNOWLEDGE_CENTER', 'AI_SQL_WORKBENCH', 'DATABASE_EXPLORER', 'CONSOLE_MAINTENANCE',
      'ADMINISTRATION_SETTINGS', 'ADMINISTRATION_POLICIES', 'ADMINISTRATION_HEALTH'].includes(page[0])
        && code && /^[A-Za-z0-9][A-Za-z0-9_.-]{0,59}$/.test(code)) context.code = code
  }
  function dismiss() {
    setOpen(false)
    trigger.current?.focus()
  }
  useEffect(() => { if (open) close.current?.focus() }, [open])
  return <>
    <button ref={trigger} className="copilot-trigger" aria-expanded={open} aria-controls={open ? 'copilot-sidebar' : undefined}
      onClick={() => open ? dismiss() : setOpen(true)}><Icon name="spark" size={17} />AI Copilot</button>
    {open && <aside id="copilot-sidebar" className="copilot-sidebar" aria-label="AI Copilot"
      onKeyDown={event => { if (event.key === 'Escape') { event.stopPropagation(); dismiss() } }}>
      <header><h2><Icon name="spark" size={18} />AI Copilot</h2>
        <button ref={close} className="icon-button" aria-label="Close Copilot" title="Close Copilot" onClick={dismiss}>
          <Icon name="close" />
        </button></header>
      <ScopePicker scope={scope} />
      {warehouse && <Chat key={scoped(warehouse)} warehouse={warehouse} context={context} insight={Boolean(context.route && page?.[3])} />}
    </aside>}
  </>
}

function Chat({ warehouse, context, insight }: { warehouse: Warehouse; context: Context; insight: boolean }) {
  const base = scoped(warehouse)
  const [conversations, setConversations] = useState<Conversation[]>([])
  const [selected, setSelected] = useState('')
  const [messages, setMessages] = useState<Message[]>([])
  const [draft, setDraft] = useState('')
  const [working, setWorking] = useState(false)
  const [error, setError] = useState('')
  const [reviewDelete, setReviewDelete] = useState(false)
  const [historyPage, setHistoryPage] = useState(0)
  const [hasOlder, setHasOlder] = useState(false)
  const [feedback, setFeedback] = useState<Record<string, string>>({})
  const [allowExternal, setAllowExternal] = useState(false)
  const [external, setExternal] = useState(false)
  const path = base + '/conversations'

  async function loadConversations(signal?: AbortSignal) {
    const data = await read<ApiPage<Conversation>>(path + '?size=50', signal)
    setConversations(data.items)
  }
  useEffect(() => {
    const abort = new AbortController()
    read<ApiPage<Conversation>>(path + '?size=50', abort.signal).then(data => setConversations(data.items))
      .catch(error => { if (!abort.signal.aborted) setError(failure(error)) })
    read<Model>(base + '/model', abort.signal).then(data => setAllowExternal(data.allow_external_classification))
      .catch(error => { if (!abort.signal.aborted) setError(failure(error)) })
    return () => abort.abort()
  }, [base, path])

  async function loadMessages(id: string, page = 0) {
    const data = await read<ApiPage<Message>>(path + '/' + id + '/messages?page=' + page + '&size=20')
    setMessages(previous => page ? [...previous, ...data.items] : data.items)
    setHistoryPage(page)
    setHasOlder((page + 1) * 20 < data.totalElements)
  }
  async function run(action: () => Promise<void>) {
    setError('')
    setWorking(true)
    try { await action() }
    catch (error) { setError(failure(error)) }
    finally { setWorking(false) }
  }
  async function choose(id: string) {
    setSelected(id)
    setMessages([])
    setHasOlder(false)
    setReviewDelete(false)
    if (id) await loadMessages(id)
  }
  async function submit(text: string, analyze: boolean) {
    let id = selected
    if (!id) {
      const created = await send<Conversation>(path, 'POST', { title: analyze ? 'View analysis' : text.slice(0, 96) })
      id = created.id
      setSelected(id)
      setConversations(items => [created, ...items])
    }
    await send<Reply>(path + '/' + id + '/messages', 'POST', {
      key: crypto.randomUUID(), message: text, ...context, insight: analyze, external: external && allowExternal,
    })
    if (!analyze) setDraft('')
    await Promise.all([loadMessages(id), loadConversations()])
  }
  const record = conversations.find(item => item.id === selected)
  return <>
    <p className="copilot-context">Context {context.route ? human(context.route) : 'Warehouse only'}{context.reference ? ' · #' + context.reference : ''}{context.code ? ' · ' + context.code : ''}</p>
    <div className="copilot-actions">
      <label>Conversation<select disabled={working} value={selected} onChange={event => void run(() => choose(event.target.value))}>
        <option value="">New conversation</option>
        {conversations.map(item => <option key={item.id} value={item.id}>{item.title}</option>)}
      </select></label>
      {selected && <button disabled={working} onClick={() => void run(() => choose(''))}>New conversation</button>}
    </div>
    {insight && <button disabled={working} onClick={() => void run(() => submit('Analyze this view', true))}>Analyze this view</button>}
    <div className="copilot-history" aria-label="Conversation history">
      {hasOlder && <button disabled={working} onClick={() => void run(() => loadMessages(selected, historyPage + 1))}>Load older messages</button>}
      {[...messages].reverse().map(message => <article key={message.id} className={message.role === 'USER' ? 'copilot-user' : 'copilot-reply'}>
        <p>{message.content}</p>
        {message.reply && <Answer reply={message.reply} warehouse={warehouse} disabled={working}
          rating={feedback[message.reply.requestId]} rate={(id, rating) => void run(async () => {
            await send(path + '/' + selected + '/requests/' + id + '/feedback', 'POST', { rating })
            setFeedback(previous => ({ ...previous, [id]: rating }))
          })} />}
      </article>)}
    </div>
    {working && <p role="status">Copilot request in progress…</p>}
    {error && <p className="error-message" role="alert">{error}</p>}
    <form onSubmit={event => { event.preventDefault(); if (draft.trim()) void run(() => submit(draft.trim(), false)) }}>
      <label>Ask the Copilot<textarea rows={3} maxLength={1200} value={draft} onChange={event => setDraft(event.target.value)} /></label>
      {allowExternal && <label className="copilot-opt-in"><input type="checkbox" checked={external}
        onChange={event => setExternal(event.target.checked)} /> Check intent labels with Gemini</label>}
      <div className="copilot-actions">
        <button className="primary" disabled={working || !draft.trim()}>Send question</button>
        {['Open wave planning', 'Show failed jobs'].map(question => <button type="button" key={question}
          disabled={working} onClick={() => setDraft(question)}>{question}</button>)}
      </div>
    </form>
    {record && (reviewDelete ? <div className="copilot-actions">
      <button disabled={working} onClick={() => void run(async () => {
        await request(path + '/' + record.id, { method: 'DELETE', headers: match(record.version) })
        await choose('')
        await loadConversations()
      })}>Confirm deletion</button>
      <button disabled={working} onClick={() => setReviewDelete(false)}>Keep conversation</button>
    </div> : <button disabled={working} onClick={() => setReviewDelete(true)}>Delete conversation</button>)}
  </>
}

function Answer({ reply, warehouse, rate, disabled, rating }: {
  reply: Reply; warehouse: Warehouse; disabled: boolean; rating?: string; rate: (id: string, rating: string) => void
}) {
  return <>
    <small>{human(reply.category)} · {reply.provider === 'LOCAL' ? 'Local rules' : reply.model ?? 'Service unavailable'}</small>
    {reply.interpretation && <p>{reply.interpretation}</p>}
    {reply.evidence.map((row, index) => <details key={index} open={index === 0}>
      <summary>{human(row.classification)} · {human(row.source)}{row.reference ? ' #' + row.reference : ''}</summary>
      <dl>{Object.entries(row.values).map(([field, value]) => <div key={field}><dt>{human(field)}</dt><dd>{value}</dd></div>)}</dl>
    </details>)}
    {reply.navigation && <SafeLink target={reply.navigation} warehouse={warehouse} />}
    {reply.proposal && <section className="copilot-proposal" aria-label="Review-only action proposal">
      <strong>{human(reply.proposal.operation)} #{reply.proposal.target}</strong>
      <p>{reply.proposal.effect}</p><p>Required permission {reply.proposal.permission}</p>
      <SafeLink target={reply.proposal.review} warehouse={warehouse} />
    </section>}
    <div className="copilot-actions">
      {reply.status === 'COMPLETED' && (rating ? <small>Feedback saved</small> : <>
        <button disabled={disabled} onClick={() => rate(reply.requestId, 'HELPFUL')}>Helpful</button>
        <button disabled={disabled} onClick={() => rate(reply.requestId, 'UNHELPFUL')}>Unhelpful</button>
      </>)}
      {reply.errorCode && <small>{reply.errorCode} · {reply.correlationId}</small>}
    </div>
  </>
}

type Document = { id: string; code: string; title: string; visibility: string; active: boolean; revision: string; version: string }
type Hit = { id: number; title: string; source: string; revision: string; ordinal: string; excerpt: string }
const blankDocument = { code: '', title: '', source: '', visibility: 'WAREHOUSE', content: '' }

export function KnowledgePage({ session }: { session: Session }) {
  const scope = useScope(session, ['ai.knowledge.read'])
  return <main className="copilot-knowledge">
    <h1>Knowledge Center</h1>
    <ScopePicker scope={scope} />
    {scope.warehouse && <Documents key={scoped(scope.warehouse)} warehouse={scope.warehouse}
      manage={permits(session, 'ai.knowledge.manage', scope.warehouse.tenantId, scope.warehouse.id)} />}
  </main>
}

function Documents({ warehouse, manage }: { warehouse: Warehouse; manage: boolean }) {
  const base = scoped(warehouse) + '/knowledge'
  const path = base + '/documents'
  const [records, setRecords] = useState<Document[]>([])
  const [page, setPage] = useState(0)
  const [total, setTotal] = useState(0)
  const [revision, setRevision] = useState<Document>()
  const [draft, setDraft] = useState(blankDocument)
  const [query, setQuery] = useState('')
  const [hits, setHits] = useState<Hit[]>()
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [working, setWorking] = useState(false)
  const pagePath = path + '?size=20&page=' + page
  useEffect(() => {
    const abort = new AbortController()
    read<ApiPage<Document>>(pagePath, abort.signal).then(data => { setRecords(data.items); setTotal(data.totalElements) })
      .catch(error => { if (!abort.signal.aborted) setError(failure(error)) })
    return () => abort.abort()
  }, [pagePath])
  async function run(action: () => Promise<void>) {
    setWorking(true); setError(''); setStatus('')
    try { await action() }
    catch (error) { setError(failure(error)) }
    finally { setWorking(false) }
  }
  async function refresh() {
    const data = await read<ApiPage<Document>>(pagePath)
    setRecords(data.items); setTotal(data.totalElements); setHits(undefined)
  }
  function edit(document?: Document) {
    setRevision(document)
    setDraft(document ? { ...blankDocument, code: document.code, title: document.title, visibility: document.visibility } : blankDocument)
  }
  return <>
    <form className="copilot-actions" onSubmit={event => { event.preventDefault(); void run(async () => {
      setHits(await read<Hit[]>(base + '/search?q=' + encodeURIComponent(query.trim())))
    }) }}>
      <label>Search approved knowledge<input type="search" value={query} maxLength={80} required onChange={event => setQuery(event.target.value)} /></label>
      <button disabled={working || !query.trim()}>Search knowledge</button>
    </form>
    {hits && (hits.length ? <ul>{hits.map(hit => <li key={hit.id}><strong>{hit.title}</strong><p>{hit.excerpt}</p>
      <small>{hit.source} · Revision {hit.revision} · Section {hit.ordinal}</small></li>)}</ul> : <p>No matching passages.</p>)}
    <h2>Documents</h2>
    {!records.length && <p>No documents on this page.</p>}
    <ul>{records.map(document => <li key={document.id}><strong>{document.title}</strong> · {document.code} · Revision {document.revision}
      {!document.active && ' · Inactive'}
      {manage && <span className="copilot-actions">
        <button disabled={working} onClick={() => edit(document)}>Prepare revision</button>
        {document.active && <button disabled={working} onClick={() => void run(async () => {
          await request(path + '/' + document.id, { method: 'DELETE', headers: match(document.version) })
          if (revision?.id === document.id) edit()
          await refresh(); setStatus('Document deactivated.')
        })}>Deactivate</button>}
      </span>}
    </li>)}</ul>
    <div className="copilot-actions">
      <button disabled={!page || working} onClick={() => setPage(page - 1)}>Previous documents</button>
      <button disabled={(page + 1) * 20 >= total || working} onClick={() => setPage(page + 1)}>Next documents</button>
    </div>
    {manage && <form className="copilot-publication" onSubmit={event => { event.preventDefault(); void run(async () => {
      await request(path, { method: 'PUT', headers: { ...match(revision?.version ?? '0'), 'Content-Type': 'application/json' },
        body: JSON.stringify(draft) })
      edit(); await refresh(); setStatus('Document published.')
    }) }}>
      <h2>{revision ? 'Publish a revision' : 'Publish an approved document'}</h2>
      <label>Document code<input value={draft.code} pattern="[A-Z0-9_-]{1,50}" maxLength={50} required readOnly={Boolean(revision)}
        onChange={event => setDraft({ ...draft, code: event.target.value })} /></label>
      <label>Document title<input value={draft.title} maxLength={160} required readOnly={Boolean(revision)}
        onChange={event => setDraft({ ...draft, title: event.target.value })} /></label>
      <label>Access<select value={draft.visibility} disabled={Boolean(revision)} onChange={event => setDraft({ ...draft, visibility: event.target.value })}>
        <option value="WAREHOUSE">Authorized warehouse users</option><option value="ADMINISTRATORS">Knowledge administrators</option>
      </select></label>
      <label>Source reference<input value={draft.source} required maxLength={180} onChange={event => setDraft({ ...draft, source: event.target.value })} /></label>
      <label>Approved document text<textarea rows={7} value={draft.content} maxLength={45000} required
        onChange={event => setDraft({ ...draft, content: event.target.value })} /></label>
      <div className="copilot-actions"><button className="primary" disabled={working}>Publish document</button>
        {revision && <button type="button" disabled={working} onClick={() => edit()}>Cancel revision</button>}</div>
    </form>}
    {status && <p role="status">{status}</p>}
    {error && <p role="alert">{error}</p>}
  </>
}
