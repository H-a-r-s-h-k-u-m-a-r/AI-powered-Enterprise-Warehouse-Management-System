import { useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request, send } from './catalog'
import { ScopePicker, useScope } from './Copilot'
import type { Warehouse } from './Inbound'

type Column = { name: string; type: string; nullable: boolean; description: string }
type Relation = {
  name: string; source: string; description: string; columns: Column[]
  constraints: { name: string; kind: string; columns: string; check_rule: string | null }[]; indexes: { name: string; valid: boolean; ready: boolean }[]
}
type Catalog = {
  revision: string; relations: Relation[]
  relationships: { left_relation: string; left_column: string; right_relation: string; right_column: string; predicate: string }[]
  glossary: { term: string; definition: string }[]
  statuses: { relation_name: string; status: string; meaning: string }[]
}
type Template = { code: string; relation: string; purpose: string; sql: string; parameters: Record<string, string> }
type Validation = { id: string; sql: string; expiresAt: string; maximumRows: number; columnTypes: Record<string, string> }
type Result = { columns: string[]; rows: (string | null)[][]; elapsedMs: number; truncated: boolean; historyId: string; correlationId: string; explanation: string }
type Interpretation = { model: string; interpretation: string; nextChecks: string[]; unknown: string }
type Proposal = {
  sql?: string; relation?: string; parameters?: Record<string, string>; parameterTypes?: Record<string, string>;
  columns?: string[]; maximumRows?: number; model?: string; interpretation?: string; explanation?: string;
  assumptions?: string[]; clarification?: string
}
type Saved = { id: string; name: string; sql_text: string }
type History = { id: string; kind: string; status: string; model: string | null; duration_ms: string | null; row_count: number | null; correlation_id: string }

const describe = (error: unknown) => error instanceof Error ? error.message : 'The workbench request failed.'
const scoped = (warehouse: Warehouse) => '/api/v1/copilot/tenants/' + warehouse.tenantId + '/warehouses/' + warehouse.id + '/sql'

export function Workbench({ session, explorer = false }: { session: Session; explorer?: boolean }) {
  const scope = useScope(session, ['ai.sql.read'])
  const suffix = scope.warehouse ? '?tenant=' + scope.warehouse.tenantId + '&warehouse=' + scope.warehouse.id : ''
  return <main className="sql-workbench" data-navigation-id={explorer ? 'DATABASE_EXPLORER' : 'AI_SQL_WORKBENCH'}>
    <div className="sql-heading">
      <div><h1>{explorer ? 'Database Explorer' : 'AI SQL Workbench'}</h1><p>Read-only warehouse diagnostics</p></div>
      <Link to={(explorer ? '/copilot/sql' : '/copilot/sql/explorer') + suffix}>
        {explorer ? 'SQL Workbench' : 'Database Explorer'}
      </Link>
    </div>
    <ScopePicker scope={scope} label="Workbench warehouse" />
    {scope.warehouse && <Workspace key={scoped(scope.warehouse)} warehouse={scope.warehouse} session={session} explorer={explorer} />}
  </main>
}

function Workspace({ warehouse, session, explorer }: { warehouse: Warehouse; session: Session; explorer: boolean }) {
  const base = scoped(warehouse)
  const permitsHere = (permission: string) => permits(session, permission, warehouse.tenantId, warehouse.id)
  const [catalog, setCatalog] = useState<Catalog>()
  const [templates, setTemplates] = useState<Template[]>([])
  const [saved, setSaved] = useState<Saved[]>([])
  const [history, setHistory] = useState<History[]>([])
  const [question, setQuestion] = useState('')
  const [proposal, setProposal] = useState<Proposal>()
  const [relation, setRelation] = useState('')
  const [catalogSearch, setCatalogSearch] = useState('')
  const [sql, setSql] = useState('')
  const [parameters, setParameters] = useState('{}')
  const [validation, setValidation] = useState<Validation>()
  const [result, setResult] = useState<Result>()
  const [interpretation, setInterpretation] = useState<Interpretation>()
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState('')
  const [execution, setExecution] = useState('')
  const [name, setName] = useState('')

  useEffect(() => {
    const cancel = new AbortController()
    Promise.all([
      read<Catalog>(base + '/catalog', cancel.signal),
      read<Template[]>(base + '/templates', cancel.signal),
      read<Saved[]>(base + '/saved', cancel.signal),
      read<History[]>(base + '/history', cancel.signal),
    ]).then(([discovered, library, queries, timeline]) => {
      setCatalog(discovered); setTemplates(library); setSaved(queries); setHistory(timeline)
    }).catch(error => { if (!cancel.signal.aborted) setError(describe(error)) })
    return () => cancel.abort()
  }, [base])

  async function run(label: string, action: () => Promise<void>) {
    setError(''); setStatus(''); setBusy(label)
    try { await action() }
    catch (error) { setError(describe(error)) }
    finally {
      setBusy('')
      try { setHistory(await read<History[]>(base + '/history')) }
      catch { /* The original operation owns the feedback. */ }
    }
  }

  function edit(text: string, values: string) {
    setSql(text); setParameters(values); setValidation(undefined); setResult(undefined); setInterpretation(undefined)
  }

  function query() {
    const values: unknown = JSON.parse(parameters)
    if (!values || typeof values !== 'object' || Array.isArray(values) || Object.values(values).some(value => typeof value !== 'string')) {
      throw new Error('Use a JSON object with a string value for each named parameter.')
    }
    return { sql, parameters: values }
  }

  function execute(exporting: boolean) {
    if (!validation) return
    void run(exporting ? 'Exporting rows' : 'Executing diagnostic read', async () => {
      const id = crypto.randomUUID()
      setExecution(id)
      try {
        const reply = await send<Result>(base + '/execute', 'POST', {
          validationId: validation.id, executionId: id, query: query(), export: exporting,
        })
        setInterpretation(undefined)
        setResult(reply)
        if (exporting) exportCsv(reply)
      } finally { setExecution('') }
    })
  }

  const selected = catalog?.relations.find(item => item.name === relation) ?? catalog?.relations[0]
  return <>
    {busy && <p role="status">{busy}…</p>}
    {error && <p className="error-message" role="alert">{error}</p>}
    {status && <p role="status">{status}</p>}
    <div className="sql-layout">
      <aside className="sql-explorer" aria-label="Approved schema">
        <h2>Approved relations</h2>
        <form className="sql-actions" onSubmit={event => {
          event.preventDefault()
          void run('Searching approved metadata', async () => {
            setCatalog(await read<Catalog>(base + '/catalog?q=' + encodeURIComponent(catalogSearch)))
            setRelation('')
          })
        }}>
          <label>Search approved relations<input value={catalogSearch} maxLength={100}
            onChange={event => setCatalogSearch(event.target.value)} /></label>
          <button disabled={Boolean(busy)}>Search metadata</button>
        </form>
        {catalog && !catalog.relations.length && <p>No approved relations match.</p>}
        <label>Diagnostic schema<select value={selected?.name ?? ''} onChange={event => setRelation(event.target.value)}>
          {!catalog && <option value="">Loading catalog</option>}
          {catalog?.relations.map(item => <option key={item.name} value={item.name}>{item.name}</option>)}
        </select></label>
        {selected && <>
          <p>{selected.description}</p>
          <figure className="sql-relationship"><code>diagnostics.{selected.name}</code><span aria-hidden="true"> → </span>
            <code>{selected.source}</code><figcaption>Published view and its source</figcaption></figure>
          <dl>{selected.columns.map(column => <div key={column.name}>
            <dt><code>{column.name}</code></dt><dd>{column.type}{column.nullable ? ' · nullable' : ''} · {column.description}</dd>
          </div>)}</dl>
          {selected.constraints.length > 0 && <details><summary>Source constraints</summary><ul>
            {selected.constraints.map(constraint => <li key={constraint.name}>{constraint.name} · {constraint.kind} · {constraint.columns}
              {constraint.check_rule && <pre>{constraint.check_rule}</pre>}</li>)}
          </ul></details>}
          {selected.indexes.length > 0 && <details><summary>Source index catalog</summary><ul>
            {selected.indexes.map(item => <li key={item.name}>{item.name} · {item.valid && item.ready ? 'Valid and ready' : 'Review required'}</li>)}
          </ul><p>This reports catalog flags.</p></details>}
          {catalog?.relationships.filter(item => item.left_relation === selected.name || item.right_relation === selected.name).map(edge =>
            <figure className="sql-relationship" key={edge.left_relation + edge.right_relation}>
              <code>{edge.left_relation}.{edge.left_column}</code><span aria-hidden="true"> → </span>
              <code>{edge.right_relation}.{edge.right_column}</code><figcaption>{edge.predicate}</figcaption>
            </figure>)}
          <dl>{catalog?.statuses.filter(item => item.relation_name === selected.name).map(item =>
            <div key={item.status}><dt>{item.status}</dt><dd>{item.meaning}</dd></div>)}</dl>
        </>}
        <details><summary>Business glossary</summary><dl>{catalog?.glossary.map(item =>
          <div key={item.term}><dt>{item.term}</dt><dd>{item.definition}</dd></div>)}</dl></details>
        <h2>Diagnostic query library</h2>
        <ul>{templates.filter(template => !explorer || template.relation === selected?.name).map(template => <li key={template.code}>
          {explorer ? <details><summary>{template.purpose}</summary><pre>{template.sql}</pre></details>
            : <button onClick={() => { edit(template.sql, JSON.stringify(template.parameters, null, 2)); setProposal(undefined) }}
              disabled={Boolean(busy)}>{template.purpose}</button>}
        </li>)}</ul>
      </aside>
      {!explorer && <div className="sql-content">
        {permitsHere('ai.sql.generate') && <form onSubmit={(event: FormEvent) => {
          event.preventDefault(); setProposal(undefined)
          void run('Generating a SQL proposal', async () => {
            const draft = await send<Proposal>(base + '/propose', 'POST', { question })
            setProposal(draft)
            if (draft.sql) edit(draft.sql, JSON.stringify(draft.parameters ?? {}, null, 2))
          })
        }}>
          <label>Warehouse question<input value={question} maxLength={500} required
            onChange={event => setQuestion(event.target.value)} placeholder="Show failed jobs" /></label>
          <button disabled={Boolean(busy) || !question.trim()}>Generate proposal</button>
        </form>}
        {proposal && <section className="state-panel" aria-label="SQL proposal">
          {proposal.clarification && <p>{proposal.clarification}</p>}
          {proposal.model && <small>{proposal.model} · Proposed SQL</small>}
          {proposal.interpretation && <p>{proposal.interpretation}</p>}
          {proposal.explanation && <p>{proposal.explanation}</p>}
          {proposal.columns && <dl>
            <div><dt>Approved relation</dt><dd><code>diagnostics.{proposal.relation}</code></dd></div>
            <div><dt>Expected columns</dt><dd>{proposal.columns.join(', ')}</dd></div>
            <div><dt>Maximum rows</dt><dd>{proposal.maximumRows}</dd></div>
            {Object.entries(proposal.parameterTypes ?? {}).map(([name, type]) =>
              <div key={name}><dt><code>{name}</code></dt><dd>{type}</dd></div>)}
          </dl>}
          {proposal.assumptions?.map((assumption, index) => <p key={index}>{assumption}</p>)}
        </section>}
        <form onSubmit={event => { event.preventDefault(); void run('Validating SQL', async () => {
          const checked = await send<Validation>(base + '/validate', 'POST', query())
          setValidation(checked); setStatus('Query validated. Review the approved SQL before executing.')
        }) }}>
          <label>PostgreSQL query<textarea className="sql-editor" rows={8} value={sql} maxLength={4000} spellCheck={false}
            onChange={event => edit(event.target.value, parameters)} /></label>
          <label>Named parameters (JSON)<textarea className="sql-editor" rows={3} value={parameters} maxLength={950}
            onChange={event => edit(sql, event.target.value)} /></label>
          <button type="submit" disabled={Boolean(busy) || !sql.trim()}>Validate SQL</button>
        </form>
        {validation && <section className="state-panel" aria-label="Validated query">
          <h2>Validated query</h2><pre>{validation.sql}</pre>
          <p>Up to {validation.maximumRows} rows · Approval expires {new Date(validation.expiresAt).toLocaleTimeString()}</p>
          {Object.keys(validation.columnTypes).length > 0 && <dl>{Object.entries(validation.columnTypes).map(([name, type]) =>
            <div key={name}><dt><code>{name}</code></dt><dd>{type}</dd></div>)}</dl>}
          <div className="sql-actions">
            {permitsHere('ai.sql.execute') && <button className="primary" disabled={Boolean(busy)} onClick={() => execute(false)}>Execute read-only query</button>}
            {permitsHere('ai.sql.export') && permitsHere('ai.sql.execute') && <button disabled={Boolean(busy)}
              onClick={() => execute(true)}>Execute and export CSV</button>}
            <button disabled={Boolean(busy)} onClick={() => void run('Recording feedback', async () => {
              await request(base + '/feedback', { method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ validationId: validation.id, rating: 'HELPFUL' }) })
              setStatus('Feedback recorded.')
            })}>Mark helpful</button>
          </div>
        </section>}
        {execution && <button onClick={() => void request(base + '/executions/' + execution + '/cancel', { method: 'POST' })
          .then(() => setStatus('Cancellation requested.')).catch(error => setError(describe(error)))}>Cancel execution</button>}
        {result && <section aria-label="Query results">
          <h2>Query results</h2>
          <p>{result.rows.length} rows · {result.elapsedMs} ms{result.truncated ? ' · Size limit reached' : ''}</p>
          <p>{result.explanation}</p><small>Correlation {result.correlationId}</small>
          {permitsHere('ai.sql.generate') && <div className="sql-actions"><button disabled={Boolean(busy)}
            onClick={() => void run('Explaining observed evidence', async () => {
              setInterpretation(await send<Interpretation>(base + '/history/' + result.historyId + '/explain', 'POST', {}))
            })}>Explain with Gemini</button></div>}
          {interpretation && <div className="state-panel">
            <h3>AI interpretation</h3><small>{interpretation.model}</small>
            <p>{interpretation.interpretation}</p>
            <p>{interpretation.unknown}</p>
            {interpretation.nextChecks.length > 0 && <ul>{interpretation.nextChecks.map((step, index) => <li key={index}>{step}</li>)}</ul>}
          </div>}
          <div className="sql-results"><table><thead><tr>{result.columns.map(column => <th key={column}>{column}</th>)}</tr></thead>
            <tbody>{result.rows.map((row, index) => <tr key={index}>{row.map((value, col) =>
              <td key={col}>{value ?? '—'}</td>)}</tr>)}</tbody></table></div>
        </section>}
        <h2>Saved queries</h2>
        {validation && permitsHere('ai.sql.execute') && <form className="sql-actions" onSubmit={event => {
          event.preventDefault()
          void run('Saving validated SQL', async () => {
            await send(base + '/saved', 'POST', { validationId: validation.id, name })
            setSaved(await read<Saved[]>(base + '/saved')); setName(''); setStatus('Query saved.')
          })
        }}>
          <label>Saved query name<input value={name} required maxLength={80} onChange={event => setName(event.target.value)} /></label>
          <button disabled={Boolean(busy) || !name.trim()}>Save validated SQL</button>
        </form>}
        <ul>{saved.map(query => <li key={query.id}><button disabled={Boolean(busy)}
          onClick={() => edit(query.sql_text, '{}')}>{query.name}</button></li>)}</ul>
        <h2>Query history</h2>
        <ul>{history.map(item => <li key={item.id}>{item.kind} · {item.status}
          {item.model && ' · ' + item.model}{item.duration_ms && ' · ' + item.duration_ms + ' ms'}
          {item.row_count !== null && ' · ' + item.row_count + ' rows'}</li>)}</ul>
      </div>}
    </div>
  </>
}

function exportCsv(result: Result) {
  const cells = (row: (string | null)[]) => row.map(item => {
    const value = item ?? ''
    const literal = /^[\s]*[=+\-@]/.test(value) ? "'" + value : value
    return '"' + literal.replaceAll('"', '""') + '"'
  }).join(',')
  const uri = URL.createObjectURL(new Blob([[cells(result.columns), ...result.rows.map(cells)].join('\r\n')], { type: 'text/csv' }))
  const download = document.createElement('a')
  download.href = uri; download.download = 'warehouse-diagnostic.csv'; download.click()
  window.setTimeout(() => URL.revokeObjectURL(uri), 5000)
}
