import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { useSearchParams } from 'react-router-dom'
import { permits } from './auth'
import type { Session } from './auth'
import { CatalogError, deleteItem, loadCatalog, read, saveItem } from './catalog'
import type { CatalogItem, CatalogPage, CatalogWrite } from './catalog'

const levels = [
  { title: 'Tenants', item: 'tenant', next: 'Companies' },
  { title: 'Companies', item: 'company', next: 'Warehouses' },
  { title: 'Warehouses', item: 'warehouse', next: 'Zones' },
  { title: 'Zones', item: 'zone', next: 'Locations' },
  { title: 'Locations', item: 'location', next: null },
] as const

type Level = (typeof levels)[number]
type Load = { status: 'loading' } | { status: 'ready'; result: CatalogPage } | { status: 'error'; message: string }
type Editor = { action: 'create' } | { action: 'edit' | 'delete'; record: CatalogItem }

function collectionPath(scope: CatalogItem[]) {
  const base = '/api/v1'
  switch (scope.length) {
    case 0: return `${base}/tenants`
    case 1: return `${base}/tenants/${scope[0].id}/companies`
    case 2: return `${base}/companies/${scope[1].id}/warehouses`
    case 3: return `${base}/warehouses/${scope[2].id}/zones`
    default: return `${base}/warehouses/${scope[2].id}/zones/${scope[3].id}/locations`
  }
}

function errorMessage(error: unknown) {
  return error instanceof CatalogError ? error.message : 'The server could not be reached. Try again.'
}

export function BackendStatus() {
  const [status, setStatus] = useState('Checking backend')

  useEffect(() => {
    const request = new AbortController()
    async function check() {
      try {
        const response = await fetch('/actuator/health', { signal: request.signal, cache: 'no-store' })
        const health = await response.json()
        setStatus(response.ok && health.status === 'UP' ? 'Backend online' : 'Backend unavailable')
      } catch {
        if (!request.signal.aborted) setStatus('Backend unavailable')
      }
    }
    void check()
    return () => request.abort()
  }, [])

  return <span className="backend-status" role="status" title={status}
    data-state={status === 'Backend online' ? 'online' : status === 'Backend unavailable' ? 'offline' : 'pending'}>{status}</span>
}

function CatalogEditor({ editor, level, path, onClose, onSaved }: {
  editor: Editor
  level: Level
  path: string
  onClose: () => void
  onSaved: (deleted: boolean) => void
}) {
  const record = editor.action === 'create' ? undefined : editor.record
  const [input, setInput] = useState<CatalogWrite>({ code: record?.code ?? '', name: record?.name ?? '' })
  const [message, setMessage] = useState('')
  const [fields, setFields] = useState<Record<string, string>>({})
  const [pending, setPending] = useState(false)
  const deleting = editor.action === 'delete'
  const title = `${editor.action === 'create' ? 'Add' : deleting ? 'Delete' : 'Edit'} ${level.item}`

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setMessage('')
    setFields({})
    setPending(true)
    try {
      if (editor.action === 'delete') {
        await deleteItem(path, editor.record.id)
      } else {
        await saveItem(path, input, record)
      }
      onSaved(deleting)
    } catch (error) {
      setMessage(errorMessage(error))
      if (error instanceof CatalogError) setFields(error.fields)
    } finally {
      setPending(false)
    }
  }

  return (
    <section className="editor" aria-labelledby="editor-title">
      <h2 id="editor-title">{title}</h2>
      <form aria-labelledby="editor-title" onSubmit={submit}>
        {deleting ? <p>Delete <strong>{record?.name}</strong> ({record?.code})?</p> : (
          <>
            <label htmlFor="record-code">Code</label>
            <input id="record-code" required maxLength={32} value={input.code} disabled={pending}
              aria-invalid={Boolean(fields.code)} aria-describedby="code-help"
              onChange={event => setInput({ ...input, code: event.target.value.toUpperCase() })} />
            <p id="code-help" className={fields.code ? 'field-error' : 'field-help'}>
              {fields.code ?? 'Use letters, digits, hyphens or underscores.'}
            </p>
            <label htmlFor="record-name">Name</label>
            <input id="record-name" required maxLength={120} value={input.name} disabled={pending}
              aria-invalid={Boolean(fields.name)} aria-describedby={fields.name ? 'name-error' : undefined}
              onChange={event => setInput({ ...input, name: event.target.value })} />
            {fields.name && <p id="name-error" className="field-error">{fields.name}</p>}
          </>
        )}
        {message && <p className="error-message" role="alert">{message}</p>}
        <div className="editor-actions">
          <button type="button" disabled={pending} onClick={onClose}>Cancel</button>
          <button type="submit" className={deleting ? 'danger' : 'primary'} disabled={pending}>
            {pending ? 'Working…' : deleting ? 'Confirm delete' : 'Save'}
          </button>
        </div>
      </form>
    </section>
  )
}

function Catalog({ level, path, onOpen, allowCreate, canEdit, canDelete }: {
  level: Level
  path: string
  onOpen: (record: CatalogItem) => void
  allowCreate: boolean
  canEdit: (record: CatalogItem) => boolean
  canDelete: (record: CatalogItem) => boolean
}) {
  const [query, setQuery] = useState({ page: 0, revision: 0 })
  const [load, setLoad] = useState<Load>({ status: 'loading' })
  const [editor, setEditor] = useState<Editor | null>(null)
  const [notice, setNotice] = useState('')

  useEffect(() => {
    const request = new AbortController()
    loadCatalog(path, query.page, request.signal)
      .then(result => { if (!request.signal.aborted) setLoad({ status: 'ready', result }) })
      .catch(error => {
        if (!request.signal.aborted) setLoad({ status: 'error', message: errorMessage(error) })
      })
    return () => request.abort()
  }, [path, query])

  function refresh(page = query.page) {
    setLoad({ status: 'loading' })
    setQuery(previous => ({ page, revision: previous.revision + 1 }))
  }

  function saved(deleted: boolean) {
    const action = editor?.action
    setEditor(null)
    setNotice(deleted ? 'Record deleted.' : 'Record saved.')
    const lastItemOnPage = load.status === 'ready' && load.result.items.length === 1
    refresh(action === 'create' ? 0 : deleted && lastItemOnPage ? Math.max(0, query.page - 1) : query.page)
  }

  return (
    <div className="catalog">
      <div className="catalog-heading">
        <div>
          <h1>{level.title}</h1>
          {load.status === 'ready' && (
            <p className="record-count">{`${load.result.totalElements} ${load.result.totalElements === 1 ? 'record' : 'records'}`}</p>
          )}
        </div>
        {allowCreate && <button className="primary" disabled={load.status !== 'ready' || Boolean(editor)}
          onClick={() => { setNotice(''); setEditor({ action: 'create' }) }}>
          + Add {level.item}
        </button>}
      </div>
      {notice && <p className="notice" role="status">{notice}</p>}
      {editor && <CatalogEditor
        editor={editor} level={level} path={path} onClose={() => setEditor(null)} onSaved={saved} />}
      {load.status === 'loading' && <p className="state-panel" role="status">Loading {level.title.toLowerCase()}…</p>}
      {load.status === 'error' && (
        <div className="state-panel" role="alert">
          <p>{load.message}</p>
          <button onClick={() => refresh()}>Retry</button>
        </div>
      )}
      {load.status === 'ready' && (
        <section className="table-panel" aria-label={`${level.title} results`}>
          {load.result.items.length === 0 ? (
            <p className="state-panel">{load.result.totalElements ? 'This page is empty.' : `No ${level.title.toLowerCase()} in this scope yet.`}</p>
          ) : (
            <div className="table-scroll">
              <table>
                <thead><tr><th scope="col">Code</th><th scope="col">Name</th><th scope="col">Actions</th></tr></thead>
                <tbody>
                  {load.result.items.map(record => (
                    <tr key={record.id}>
                      <td className="record-code">{record.code}</td>
                      <td>{record.name}</td>
                      <td className="row-actions">
                        {level.next && <button disabled={Boolean(editor)} onClick={() => onOpen(record)}>Open {level.next.toLowerCase()}</button>}
                        {canEdit(record) && <button disabled={Boolean(editor)} onClick={() => { setNotice(''); setEditor({ action: 'edit', record }) }}>
                          Edit<span className="sr-only"> {record.code}</span>
                        </button>}
                        {canDelete(record) && <button disabled={Boolean(editor)} onClick={() => { setNotice(''); setEditor({ action: 'delete', record }) }}>
                          Delete<span className="sr-only"> {record.code}</span>
                        </button>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {(load.result.totalPages > 1 || query.page > 0) && (
            <nav className="pagination" aria-label="Pagination">
              <button disabled={Boolean(editor) || query.page === 0} onClick={() => refresh(query.page - 1)}>Previous</button>
              <span>Page {query.page + 1} of {Math.max(load.result.totalPages, query.page + 1)}</span>
              <button disabled={Boolean(editor) || query.page + 1 >= load.result.totalPages}
                onClick={() => refresh(query.page + 1)}>Next</button>
            </nav>
          )}
        </section>
      )}
    </div>
  )
}

type ScopeLoad = { key: string; records: CatalogItem[]; error?: string }

export function CatalogWorkspace({ session }: { session: Session }) {
  const [search, setSearch] = useSearchParams()
  const scopeKey = search.get('scope') ?? ''
  const [selection, setSelection] = useState<ScopeLoad>({ key: '', records: [] })

  useEffect(() => {
    if (selection.key === scopeKey) return
    const request = new AbortController()
    async function openScope() {
      try {
        const ids = scopeKey === '' ? [] : scopeKey.split(',')
        if (ids.length > 4 || ids.some(id => !/^[1-9][0-9]{0,18}$/.test(id))) {
          throw new CatalogError('This catalog link is invalid.')
        }
        const records: CatalogItem[] = []
        for (const id of ids) {
          records.push(await read<CatalogItem>(collectionPath(records) + '/' + id, request.signal))
        }
        if (!request.signal.aborted) setSelection({ key: scopeKey, records })
      } catch (error) {
        if (!request.signal.aborted) setSelection({ key: scopeKey, records: [], error: errorMessage(error) })
      }
    }
    void openScope()
    return () => request.abort()
  }, [scopeKey, selection.key])

  function setScope(records: CatalogItem[]) {
    const key = records.map(record => record.id).join(',')
    setSelection({ key, records })
    setSearch(key ? { scope: key } : {})
  }

  if (selection.key !== scopeKey) return <main><p role="status">Opening catalog…</p></main>
  if (selection.error) return <main><p role="alert">{selection.error}</p>
    <button onClick={() => setScope([])}>Return to tenants</button></main>

  const scope = selection.records
  const path = collectionPath(scope)
  const level = levels[scope.length]
  const write = (tenantId?: string, warehouseId?: string) => permits(session, 'catalog.write', tenantId, warehouseId)
  const canEdit = (record: CatalogItem) => write(scope[0]?.id ?? record.id, scope[2]?.id ?? (
    level.item === 'warehouse' ? record.id : undefined
  ))

  return (
      <div className="workspace">
        <aside className="sidebar">
          <nav aria-label="Enterprise foundation">
            <h2>Enterprise foundation</h2>
            <ol>
              {levels.map((entry, index) => (
                <li key={entry.title}>
                  <button aria-current={index === scope.length ? 'page' : undefined}
                    disabled={index > scope.length} onClick={() => setScope(scope.slice(0, index))}>
                    {entry.title}
                  </button>
                </li>
              ))}
            </ol>
          </nav>
        </aside>
        <main>
          {scope.length > 0 && (
            <nav className="breadcrumbs" aria-label="Selected scope">
              <ol>
                <li><button onClick={() => setScope([])}>Tenants</button></li>
                {scope.map((record, index) => (
                  <li key={levels[index].title}>
                    <button onClick={() => setScope(scope.slice(0, index + 1))}>{record.name}</button>
                  </li>
                ))}
              </ol>
            </nav>
          )}
          <Catalog key={path} level={level} path={path} onOpen={record => setScope([...scope, record])}
            allowCreate={write(scope[0]?.id, scope[2]?.id)} canEdit={canEdit}
            canDelete={record => level.item === 'tenant' ? write() : canEdit(record)} />
        </main>
      </div>
  )
}
