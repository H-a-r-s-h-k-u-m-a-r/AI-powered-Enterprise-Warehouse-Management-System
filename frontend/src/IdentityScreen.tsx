import { useState } from 'react'
import type { FormEvent } from 'react'
import { NavLink } from 'react-router-dom'
import { request, send } from './catalog'
import { Pager, useResource } from './WorkspacePages'
import type { ResultPage } from './WorkspacePages'

const identity = '/api/v1/iam'
type User = { id: string; subject: string; displayName: string; kind: string; enabled: boolean }
type Scope = 'GLOBAL' | 'TENANT' | 'WAREHOUSE'
type Role = { id: string; code: string; name: string; scope: Scope; systemRole: boolean; permissions: string[] }
type Permission = { code: string; name: string; globalOnly: boolean }
type Grant = { id: string; roleCode: string; tenantId: string | null; warehouseId: string | null }

function message(error: unknown) {
  return error instanceof Error ? error.message : 'The change could not be saved.'
}

function UserEditor({ user, onSaved, onCancel }: { user: User | null; onSaved: () => void; onCancel: () => void }) {
  const [error, setError] = useState('')
  const [working, setWorking] = useState(false)
  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    setWorking(true)
    setError('')
    try {
      const displayName = String(fields.get('name'))
      if (user) await send<User>(identity + '/users/' + user.id, 'PUT', { displayName, enabled: fields.has('enabled') })
      else await send<User>(identity + '/users', 'POST', { displayName, subject: String(fields.get('subject')) })
      onSaved()
    } catch (exception) { setError(message(exception)) }
    finally { setWorking(false) }
  }
  return <section className="editor">
    <h2 id="user-form-title">{user ? 'Edit user' : 'Add Keycloak user'}</h2>
    <form aria-labelledby="user-form-title" onSubmit={save}>
      <fieldset disabled={working}>
        {!user && <><label htmlFor="identity-subject">Keycloak subject</label>
          <input id="identity-subject" name="subject" required maxLength={255} /></>}
        <label htmlFor="identity-name">Display name</label>
        <input id="identity-name" name="name" defaultValue={user?.displayName} required maxLength={120} />
        {user && <label className="check-row"><input type="checkbox" name="enabled" defaultChecked={user.enabled} />
          Enabled</label>}
        {error && <p className="error-message" role="alert">{error}</p>}
        <div className="editor-actions"><button type="button" onClick={onCancel}>Cancel</button>
          <button className="primary" type="submit">Save user</button></div>
      </fieldset>
    </form>
  </section>
}

function Grants({ user, onClose }: { user: User; onClose: () => void }) {
  const path = identity + '/users/' + user.id + '/grants'
  const [revision, reload] = useState(0)
  const [roleId, chooseRole] = useState('')
  const [roleSearch, setRoleSearch] = useState('')
  const [roleQuery, setRoleQuery] = useState('')
  const [rolePage, setRolePage] = useState(0)
  const [error, setError] = useState('')
  const [working, setWorking] = useState(false)
  const roles = useResource<ResultPage<Role>>(
    identity + '/roles?size=50&page=' + rolePage + '&q=' + encodeURIComponent(roleQuery),
  )
  const result = useResource<Grant[]>(path, revision)
  const scope = roles?.data?.items.find(role => role.id === roleId)?.scope

  async function change(action: () => Promise<unknown>) {
    setWorking(true)
    setError('')
    try { await action(); reload(value => value + 1) }
    catch (exception) { setError(message(exception)) }
    finally { setWorking(false) }
  }

  function assign(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const tenant = fields.get('tenant')
    const warehouse = fields.get('warehouse')
    void change(() => send<Grant>(path, 'POST', { roleId, tenantId: tenant || null, warehouseId: warehouse || null }))
  }

  return <section className="editor">
    <h2 id="grant-title">Role grants for {user.displayName}</h2>
    {result?.data?.length === 0 && <p>No role grants.</p>}
    <ul className="grants-list">{result?.data?.map(grant => <li key={grant.id}>
      {grant.roleCode} · {grant.warehouseId ? 'Warehouse ' + grant.warehouseId
        : grant.tenantId ? 'Tenant ' + grant.tenantId : 'Global'}
      <button disabled={working} onClick={() => void change(() => request(path + '/' + grant.id, { method: 'DELETE' }))}>
        Revoke
      </button>
    </li>)}</ul>
    <form onSubmit={event => {
      event.preventDefault()
      setRoleQuery(roleSearch.trim())
      setRolePage(0)
      chooseRole('')
    }}>
      <label htmlFor="grant-role-search">Search roles by name or code</label>
      <input id="grant-role-search" value={roleSearch} onChange={event => setRoleSearch(event.target.value)}
        type="search" maxLength={120} disabled={working} />
      <button type="submit" disabled={working}>Find roles</button>
    </form>
    {roles?.data?.items.length === 0 && <p>No matching roles.</p>}
    <form aria-labelledby="grant-title" onSubmit={assign}>
      <fieldset disabled={working || !roles?.data}>
        <label htmlFor="grant-role">Role</label>
        <select id="grant-role" value={roleId} required onChange={event => chooseRole(event.target.value)}>
          <option value="">Select role</option>
          {roles?.data?.items.map(role => <option key={role.id} value={role.id}>{role.name} ({role.scope}) · {role.code}</option>)}
        </select>
        {scope === 'TENANT' && <><label htmlFor="grant-tenant">Tenant ID</label>
          <input id="grant-tenant" name="tenant" required inputMode="numeric" pattern="[1-9][0-9]{0,18}" /></>}
        {scope === 'WAREHOUSE' && <><label htmlFor="grant-warehouse">Warehouse ID</label>
          <input id="grant-warehouse" name="warehouse" required inputMode="numeric" pattern="[1-9][0-9]{0,18}" /></>}
        <button type="submit" className="primary" disabled={!scope}>Grant role</button>
      </fieldset>
    </form>
    {roles?.data && <Pager {...roles.data} onPage={page => { setRolePage(page); chooseRole('') }} />}
    {(error || result?.error || roles?.error) && <p className="error-message" role="alert">
      {error || result?.error || roles?.error}</p>}
    <div className="editor-actions"><button onClick={onClose} disabled={working}>Close grants</button></div>
  </section>
}

function Users() {
  const [page, setPage] = useState(0)
  const [revision, reload] = useState(0)
  const [editor, setEditor] = useState<User | null>()
  const [grantUser, setGrantUser] = useState<User>()
  const result = useResource<ResultPage<User>>(identity + '/users?page=' + page, revision)
  return <>
    <div className="catalog-heading"><h1>Users</h1>
      <button className="primary" onClick={() => { setGrantUser(undefined); setEditor(null) }}>Add user</button></div>
    {editor !== undefined && <UserEditor key={editor?.id ?? 'new'} user={editor} onCancel={() => setEditor(undefined)}
      onSaved={() => { setEditor(undefined); reload(value => value + 1) }} />}
    {grantUser && <Grants key={grantUser.id} user={grantUser} onClose={() => setGrantUser(undefined)} />}
    {!result && <p role="status">Loading users…</p>}
    {result?.error && <p className="error-message" role="alert">{result.error}</p>}
    {result?.data && <section className="table-panel">
      <div className="table-scroll"><table>
        <thead><tr><th>Name</th><th>Keycloak subject</th><th>Status</th><th>Actions</th></tr></thead>
        <tbody>{result.data.items.map(user => <tr key={user.id}>
          <td>{user.displayName}</td><td><code>{user.subject}</code></td><td>{user.enabled ? 'Enabled' : 'Disabled'}</td>
          <td className="row-actions">
            <button onClick={() => { setGrantUser(undefined); setEditor(user) }}>Edit user</button>
            <button onClick={() => { setEditor(undefined); setGrantUser(user) }}>Manage grants</button>
          </td>
        </tr>)}</tbody>
      </table></div>
      <Pager {...result.data} onPage={setPage} />
    </section>}
  </>
}

function RoleEditor({ role, permissions, onSaved, onCancel }: {
  role: Role | null; permissions: Permission[]; onSaved: () => void; onCancel: () => void
}) {
  const [scope, setScope] = useState<Scope>(role?.scope ?? 'WAREHOUSE')
  const [error, setError] = useState('')
  const [working, setWorking] = useState(false)

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    setWorking(true)
    setError('')
    try {
      const input = { code: role?.code ?? String(fields.get('code')).toUpperCase(), name: String(fields.get('name')),
        scope, permissions: fields.getAll('permissions') }
      await send<Role>(identity + '/roles' + (role ? '/' + role.id : ''), role ? 'PUT' : 'POST', input)
      onSaved()
    } catch (exception) { setError(message(exception)) }
    finally { setWorking(false) }
  }

  return <section className="editor">
    <h2 id="role-form-title">{role ? 'Edit role' : 'Add role'}</h2>
    <form aria-labelledby="role-form-title" onSubmit={save}>
      <fieldset disabled={working}>
        <label htmlFor="role-code">Role code</label>
        <input id="role-code" name="code" defaultValue={role?.code} readOnly={Boolean(role)} required maxLength={40} />
        <label htmlFor="role-name">Role name</label>
        <input id="role-name" name="name" defaultValue={role?.name} required maxLength={120} />
        <label htmlFor="role-scope">Scope</label>
        <select id="role-scope" value={scope} disabled={Boolean(role)} onChange={event => setScope(event.target.value as Scope)}>
          <option value="GLOBAL">Global</option><option value="TENANT">Tenant</option><option value="WAREHOUSE">Warehouse</option>
        </select>
        <fieldset className="permission-list"><legend>Permissions</legend>
          {permissions.map(permission => <label className="check-row" key={permission.code}>
            <input type="checkbox" name="permissions" value={permission.code}
              disabled={permission.globalOnly && scope !== 'GLOBAL'}
              defaultChecked={role?.permissions.includes(permission.code)} />
            {permission.name}
          </label>)}
        </fieldset>
        {error && <p className="error-message" role="alert">{error}</p>}
        <div className="editor-actions"><button type="button" onClick={onCancel}>Cancel</button>
          <button className="primary" type="submit">Save role</button></div>
      </fieldset>
    </form>
  </section>
}

function Roles() {
  const [page, setPage] = useState(0)
  const [revision, reload] = useState(0)
  const [editor, setEditor] = useState<Role | null>()
  const roles = useResource<ResultPage<Role>>(identity + '/roles?page=' + page, revision)
  const permissions = useResource<Permission[]>(identity + '/permissions')
  return <>
    <div className="catalog-heading"><h1>Roles</h1>
      <button className="primary" disabled={!permissions?.data} onClick={() => setEditor(null)}>Add role</button></div>
    {editor !== undefined && permissions?.data && <RoleEditor key={editor?.id ?? 'new'} role={editor}
      permissions={permissions.data} onCancel={() => setEditor(undefined)}
      onSaved={() => { setEditor(undefined); reload(value => value + 1) }} />}
    {!roles && <p role="status">Loading roles…</p>}
    {(roles?.error || permissions?.error) && <p className="error-message" role="alert">
      {roles?.error || permissions?.error}</p>}
    {roles?.data && <section className="table-panel">
      <div className="table-scroll"><table>
        <thead><tr><th>Role</th><th>Scope</th><th>Permissions</th><th>Actions</th></tr></thead>
        <tbody>{roles.data.items.map(role => <tr key={role.id}>
          <td>{role.name}<br /><small>{role.code}</small></td><td>{role.scope}</td><td>{role.permissions.join(', ') || '—'}</td>
          <td className="row-actions">{role.systemRole ? 'System role' :
            <button disabled={!permissions?.data} onClick={() => setEditor(role)}>Edit permissions</button>}</td>
        </tr>)}</tbody>
      </table></div>
      <Pager {...roles.data} onPage={setPage} />
    </section>}
  </>
}

function Permissions() {
  const result = useResource<Permission[]>(identity + '/permissions')
  return <>
    <div className="catalog-heading"><h1>Permissions</h1><NavLink to="/access/roles">Manage role permissions</NavLink></div>
    {!result && <p role="status">Loading permissions…</p>}
    {result?.error && <p className="error-message" role="alert">{result.error}</p>}
    {result?.data && <section className="table-panel"><div className="table-scroll"><table>
      <thead><tr><th>Code</th><th>Capability</th><th>Scope</th></tr></thead>
      <tbody>{result.data.map(permission => <tr key={permission.code}>
        <td><code>{permission.code}</code></td><td>{permission.name}</td>
        <td>{permission.globalOnly ? 'Global only' : 'Global or assigned scope'}</td>
      </tr>)}</tbody>
    </table></div></section>}
  </>
}

export function IdentityScreen({ view }: { view: 'users' | 'roles' | 'permissions' }) {
  return <main className="full-page">
    <nav className="admin-nav" aria-label="Identity and access">
      <NavLink to="/access/users">Users</NavLink><NavLink to="/access/roles">Roles</NavLink>
      <NavLink to="/access/permissions">Permissions</NavLink>
    </nav>
    {view === 'users' ? <Users /> : view === 'roles' ? <Roles /> : <Permissions />}
  </main>
}
