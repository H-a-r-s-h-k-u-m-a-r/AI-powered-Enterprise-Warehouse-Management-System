import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { permits, type Session } from './auth'
import { read, request } from './catalog'
import { ScopePicker, useScope } from './Copilot'
import type { Warehouse } from './Inbound'
import { StatusBadge, isStatusField } from './Ui'

type Row = Record<string, string | number | boolean | null | undefined>
type Delivery = { status: string; command?: Row }
type Form = Record<string, string>
const views = {
  overview: 'Dashboard', controllers: 'Controllers', stations: 'Stations', addresses: 'Addresses',
  sessions: 'Connections', heartbeats: 'Heartbeat history', commands: 'Commands', attempts: 'Attempts', acknowledgements: 'Acknowledgements',
  history: 'Status history', events: 'Device events', exceptions: 'Exceptions', routes: 'Routes', prints: 'Print requests',
  simulator: 'Simulator', operator: 'PTL operator',
}
type View = keyof typeof views
const route = (view: View) => view === 'overview' ? '/automation' : '/automation/' + view
const statuses = ['ENABLED', 'DISABLED', 'MAINTENANCE']
const kinds = ['PTL', 'CONVEYOR', 'SORTER', 'PRINTER', 'SCANNER', 'GENERIC']
const fields: Record<Exclude<View, 'operator' | 'simulator' | 'overview'>, string[]> = {
  controllers: ['id','code','kind','status','connection_status','heartbeat_seconds','last_heartbeat_at','pending_count','failed_count','version'],
  stations: ['id','controller_id','code','zone_id','location_id','status','version'],
  addresses: ['id','station_id','controller_id','address'],
  sessions: ['id','controller_id','created_at','last_heartbeat_at','ended_at'],
  heartbeats: ['id','code','session_id','created_at','correlation_id'],
  commands: ['id','kind','controller_id','station_id','status','task_id','quantity','lease_until','version'],
  attempts: ['id','controller_id','command_id','session_id','created_at','lease_until'],
  acknowledgements: ['id','command_id','device_event_id','created_at'],
  history: ['id','command_id','status','reason_code','created_at','correlation_id'],
  events: ['id','controller_id','command_id','kind','status','reason_code','created_at','correlation_id'],
  exceptions: ['id','controller_id','command_id','device_event_id','session_id','code','created_at','correlation_id'],
  routes: ['id','destination_code','controller_id','station_id','address_id'],
  prints: ['id','controller_id','label_id','status','reprint_of','created_at','correlation_id'],
}

function title(value: string) {
  return value.replaceAll('_', ' ').replace(/^./, character => character.toUpperCase())
}

function Field({name, label, required = true, numeric = false, value, pattern}: {
  name: string; label: string; required?: boolean; numeric?: boolean; value?: string; pattern?: string
}) {
  return <label>{label}<input name={name} required={required} inputMode={numeric ? 'numeric' : 'text'}
    pattern={pattern ?? (numeric ? '[0-9]{1,19}' : undefined)} defaultValue={value} maxLength={80}/></label>
}

function Options({name, label, options, value}: {name: string; label: string; options: string[]; value?: string}) {
  return <label>{label}<select name={name} defaultValue={value}>{options.map(option =>
    <option key={option}>{option}</option>)}</select></label>
}

function Submit({busy, action, label, children}: {
  busy: boolean; action: (form: Form) => Promise<unknown>; label: string; children: ReactNode
}) {
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const fields: Form = {}
    new FormData(event.currentTarget).forEach((value, name) => { fields[name] = String(value) })
    void action(fields)
  }
  return <form onSubmit={submit} className="editor-form">
    {children}<button className="primary" disabled={busy}>{label}</button>
  </form>
}

function Grid({rows, columns, link}: {rows: Row[]; columns: string[]; link?: (row: Row) => ReactNode}) {
  return rows.length ? <div className="table-scroll"><table><thead><tr>
    {columns.map(key => <th key={key}>{title(key)}</th>)}{link && <th>Open</th>}
  </tr></thead><tbody>{rows.map(row => <tr key={String(row.id)}>
    {columns.map(key => <td key={key}>{isStatusField(key) && typeof row[key] === 'string'
      ? <StatusBadge value={String(row[key])} /> : row[key] == null ? '—' : String(row[key])}</td>)}
    {link && <td>{link(row)}</td>}
  </tr>)}</tbody></table></div> : <p>No records found.</p>
}

export function Automation({session}: {session: Session}) {
  const scope = useScope(session, ['automation.read'], true, 'automation')
  const {pathname, search} = useLocation()
  const segment = pathname.split('/')[2]
  const view: View = segment && Object.hasOwn(views, segment) ? segment as View : 'overview'
  const record = new URLSearchParams(search).get('record') ?? ''
  return <main className="sql-workbench" data-navigation-id={view === 'exceptions' ? 'AUTOMATION_EXCEPTIONS' : 'AUTOMATION_CONSOLE'}>
    <div className="sql-heading"><h1>Automation Console</h1></div>
    <ScopePicker scope={scope} label="Automation warehouse"/>
    {scope.warehouse && <Workspace key={scope.warehouse.id + ':' + view + ':' + record}
      warehouse={scope.warehouse} session={session} view={view} record={record}/>}
  </main>
}

function Workspace({warehouse, session, view, record}: {warehouse: Warehouse; session: Session; view: View; record: string}) {
  const base = '/api/v1/automation/tenants/' + warehouse.tenantId + '/warehouses/' + warehouse.id
  const can = (permission: string) => permits(session, permission, warehouse.tenantId, warehouse.id)
  const href = (target: View, id?: unknown) => route(target) + '?tenant=' + warehouse.tenantId + '&warehouse='
    + warehouse.id + (id ? '&record=' + String(id) : '')
  const [rows, setRows] = useState<Row[]>([])
  const [cursor, setCursor] = useState('0')
  const [revision, refresh] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [assignment, setAssignment] = useState<Row>()
  const [delivery, setDelivery] = useState<Delivery>()
  const [message, setMessage] = useState<Form>()
  const [controller, setController] = useState('')
  const [connection, setConnection] = useState('')
  const canDiagnose = can('automation.diagnose')
  const run = async (action: () => Promise<unknown>, success: string) => {
    setBusy(true)
    setError('')
    setNotice('')
    try {
      await action()
      setNotice(success)
      refresh(value => value + 1)
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : 'The request failed.')
    } finally {
      setBusy(false)
    }
  }
  const write = async <T,>(suffix: string, body: object, method = 'POST', version?: string, key?: string): Promise<T> => {
    const response = await request(base + suffix, {method, headers: {'Content-Type': 'application/json',
      ...(version === undefined ? {} : {'If-Match': '"' + version + '"'}),
      ...(key === undefined ? {} : {'Idempotency-Key': key})}, body: JSON.stringify(body)})
    return response.json()
  }
  const loadAssignment = useCallback(async (id: string) => {
    if (/^[1-9][0-9]{0,18}$/.test(id)) setAssignment(await read<Row>(base + '/ptl/' + id))
  }, [base])
  useEffect(() => {
    const abort = new AbortController()
    const report = (failure: unknown) => {
      if (!abort.signal.aborted) setError(failure instanceof Error ? failure.message : 'Loading failed.')
    }
    if (view === 'operator' && record) void loadAssignment(record).catch(report)
    if ((view === 'operator' || view === 'simulator') || (view === 'exceptions' && !canDiagnose)) return () => abort.abort()
    const resource = view === 'overview' ? 'controllers' : view
    void read<Row[]>(base + '/' + resource + '?after=' + cursor, abort.signal).then(setRows).catch(report)
    return () => abort.abort()
  }, [base, cursor, revision, view, canDiagnose, record, loadAssignment])

  const form = (label: string, action: (input: Form) => Promise<unknown>, children: ReactNode) =>
    <Submit busy={busy} action={input => run(() => action(input), label + ' completed.')} label={label}>{children}</Submit>
  const saveController = (input: Form) => write(input.id ? '/controllers/' + input.id : '/controllers', {
    code: input.code, kind: input.kind, status: input.status, serviceAccountId: input.account || null,
    heartbeatSeconds: Number(input.heartbeat), acknowledgementSeconds: Number(input.acknowledgement), queueSeconds: Number(input.queue),
  }, input.id ? 'PUT' : 'POST', input.id ? input.version : undefined)
  const simulatorPath = (action: string, selected = controller) => '/simulator/' + selected + '/' + action
  const sessionStorageKey = (selected: string) => 'warehouseos.automation.' + warehouse.id + '.' + selected
  const endpoint = (action: string, payload: object) => write<Row>(simulatorPath(action), payload)
  const sendEvent = (type: string, extra: Form = {}) => {
    const command = delivery?.command
    const references = ['ACK','PICK','SHORT_PICK','SORTED','PRINT_FAILED'].includes(type) && command
      ? {commandId: String(command.id), addressId: String(command.address_id), correlationId: String(command.correlation_id)} : {}
    const payload = {...references, ...extra, type, session: connection, messageId: crypto.randomUUID()} as Form
    setMessage(payload)
    return endpoint('events', payload)
  }
  const seeTable = view !== 'simulator' && view !== 'operator' && (view !== 'exceptions' || canDiagnose)
  return <>
    <nav aria-label="Automation pages" className="sql-tabs">
      {(Object.keys(views) as View[]).filter(key => key !== 'simulator' || can('automation.simulate'))
        .filter(key => key !== 'exceptions' || canDiagnose)
        .filter(key => key !== 'operator' || can('execution.read'))
        .map(key => <Link key={key} to={href(key)} aria-current={view === key ? 'page' : undefined}>{views[key]}</Link>)}
    </nav>
    <h2>{views[view]}</h2>
    {error && <p role="alert" className="error-message">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    {view === 'overview' && <p>WarehouseOS HTTP simulator. Acknowledgements record device acceptance.</p>}
    {canDiagnose && (view === 'overview' || view === 'exceptions') &&
      <button disabled={busy} onClick={() => void run(() => write('/diagnostics/sweep', {}), 'Diagnostics refreshed.')}>Check timeouts</button>}
    {view === 'controllers' && can('automation.manage') && form('Save controller', saveController, <>
      <Field name="code" label="Controller code" pattern="[A-Z0-9][A-Z0-9_\-]{0,39}"/>
      <Options name="kind" label="Controller type" options={kinds}/><Options name="status" label="Status" options={statuses}/>
      <Field name="account" label="Device service account ID" numeric required={false}/><Field name="heartbeat" label="Heartbeat seconds" numeric value="15"/>
      <Field name="acknowledgement" label="Acknowledgement seconds" numeric value="15"/><Field name="queue" label="Queue seconds" numeric value="120"/>
      <Field name="id" label="Controller ID for revision" numeric required={false}/>
      <Field name="version" label="Current controller revision" numeric required={false}/>
    </>)}
    {view === 'stations' && can('automation.manage') && <>
      {form('Register station', input => write('/stations', {code: input.code, controllerId: input.controller, zoneId: input.zone || null,
        locationId: input.location || null}), <><Field name="code" label="Station code"/><Field name="controller" label="Controller ID" numeric/>
        <Field name="zone" label="Zone ID" numeric required={false}/><Field name="location" label="Source location ID" numeric required={false}/></>)}
      {form('Change station status', input => write('/stations/' + input.id + '/status', {status: input.status}, 'PUT', input.version),
        <><Field name="id" label="Station ID" numeric/><Field name="version" label="Current station revision" numeric/>
          <Options name="status" label="Station status" options={statuses}/></>)}
    </>}
    {view === 'addresses' && can('automation.manage') && form('Register address', input => write('/addresses',
      {stationId: input.station, address: input.address}), <><Field name="station" label="Station ID" numeric/><Field name="address" label="Device address"/></>)}
    {view === 'routes' && can('automation.manage') && form('Register route', input => write('/routes',
      {addressId: input.address, destinationCode: input.destination}), <><Field name="address" label="Sorter address ID" numeric/>
      <Field name="destination" label="Destination code"/></>)}
    {view === 'prints' && can('automation.dispatch') && form('Queue print', input => write('/prints',
      {addressId: input.address, labelId: input.label, reprintOf: input.parent || null}, 'POST', undefined, crypto.randomUUID()),
      <><Field name="address" label="Printer address ID" numeric/><Field name="label" label="Internal label ID" numeric/>
        <Field name="parent" label="Failed print ID for reprint" numeric required={false}/></>)}
    {view === 'commands' && can('automation.dispatch') && form('Cancel command', input => write('/commands/' + input.id + '/cancel',
      {}, 'POST', input.version), <><Field name="id" label="Command ID" numeric/><Field name="version" label="Current command revision" numeric/></>)}
    {view === 'simulator' && can('automation.simulate') && <>
      {form('Connect simulator', async input => {
        const next = sessionStorage.getItem(sessionStorageKey(input.controller)) ?? crypto.randomUUID()
        await write(simulatorPath('connect', input.controller), {session: next})
        sessionStorage.setItem(sessionStorageKey(input.controller), next)
        setController(input.controller)
        setConnection(next)
        setDelivery(undefined)
        setMessage(undefined)
      }, <Field name="controller" label="Controller ID" numeric/>)}
      {connection && <section>
        <h3>Controller {controller}</h3>
        <div className="toolbar">
          <button disabled={busy} onClick={() => void run(() => sendEvent('HEARTBEAT'), 'Heartbeat recorded.')}>Heartbeat</button>
          <button disabled={busy} onClick={() => void run(async () => {
            setDelivery(await write<Delivery>(simulatorPath('poll'), {session: connection}))
          }, 'Poll completed.')}>Poll for command</button>
          <button disabled={busy} onClick={() => void run(async () => {
            await endpoint('disconnect', {session: connection})
            sessionStorage.removeItem(sessionStorageKey(controller))
            setConnection('')
            setDelivery(undefined)
            setMessage(undefined)
          }, 'Simulator disconnected.')}>Disconnect simulator</button>
          {message && <button disabled={busy} onClick={() => void run(() => endpoint('events', message), 'Event replay received.')}>Repeat last event</button>}
        </div>
        {delivery && <p>{delivery.command ? 'Command #' + delivery.command.id + ' · ' + delivery.command.kind
          + ' · ' + delivery.command.address : title(delivery.status)}</p>}
        {delivery?.command && <>
          <button disabled={busy} onClick={() => void run(() => sendEvent('ACK'), 'Device acknowledgement recorded.')}>Acknowledge command</button>
          {delivery.command.kind === 'PRINT' && <button disabled={busy}
            onClick={() => void run(() => sendEvent('PRINT_FAILED'), 'Simulator print failure recorded.')}>Report print failure</button>}
          {delivery.command.kind === 'SORT' && <button disabled={busy}
            onClick={() => void run(() => sendEvent('SORTED'), 'Simulated sort recorded.')}>Confirm simulated sort</button>}
          {delivery.command.kind === 'PTL' && <>
            <p>Light {delivery.command.address} · display quantity {delivery.command.quantity}</p>
            {form('Send pick evidence', input => sendEvent('PICK', {quantity: input.quantity}),
              <Field name="quantity" label="Confirmed quantity" pattern="[0-9]+(\.[0-9]{1,6})?"/>)}
            <button disabled={busy} onClick={() => void run(() => sendEvent('SHORT_PICK'), 'Short-pick evidence recorded.')}>Send short pick</button>
            <Link to={href('operator', delivery.command.id)}>Review PTL assignment</Link>
          </>}
        </>}
        {form('Send carton scan', input => sendEvent('CARTON_SCAN', {addressId: input.address, barcode: input.barcode}),
          <><Field name="address" label="Scanner address ID" numeric/><Field name="barcode" label="Carton barcode"/></>)}
      </section>}
    </>}
    {view === 'operator' && can('execution.read') && <>
      {can('automation.dispatch') && can('execution.pick') && form('Activate picking light', async input => {
        const row = await write<Row>('/ptl', {taskId: input.task, addressId: input.address}, 'POST', input.version, crypto.randomUUID())
        await loadAssignment(String(row.id))
      }, <><Field name="task" label="Started pick task ID" numeric/><Field name="address" label="Light address ID" numeric/>
        <Field name="version" label="Current task revision" numeric/></>)}
      {form('Load assignment', input => loadAssignment(input.id), <Field name="id" label="PTL command ID" numeric/>)}
      {assignment && <section>
        <h3>Assignment #{assignment.id}</h3>
        <dl>{['status','station','address','item_code','location_code','lpn_code','display_quantity','remaining_quantity','base_uom','evidence_kind']
          .map(key => <div key={key}><dt>{title(key)}</dt><dd>{assignment[key] ?? '—'}</dd></div>)}</dl>
        {assignment.evidence_id && assignment.status === 'ACKNOWLEDGED' && can('automation.review') && can('execution.pick') &&
          (assignment.evidence_kind === 'SHORT_PICK'
            ? <button disabled={busy} onClick={() => void run(async () => {
              await request(base + '/events/' + assignment.evidence_id + '/apply-pick', {method: 'POST'})
              await loadAssignment(String(assignment.id))
            }, 'Short pick recorded in Execution.')}>Apply short pick</button>
            : form('Apply verified pick', async input => {
              const {serials, groupId, ...scans} = input
              await write('/events/' + assignment.evidence_id + '/apply-pick', {...scans, lot: scans.lot || null,
                serials: serials.split('\n').map(serial => serial.trim()).filter(Boolean), groupId: groupId || null})
              await loadAssignment(String(assignment.id))
            }, <><Field name="sourceLocation" label="Source location scan"/><Field name="sourceLpn" label="Source LPN scan"/>
              <Field name="item" label="Item scan"/><Field name="lot" label="Lot scan" required={false}/><Field name="tote" label="Tote scan"/>
              <Field name="groupId" label="Work group ID" numeric required={false}/>
              <label>Serial scans, one per line<textarea name="serials" maxLength={81000}/></label></>))}
      </section>}
    </>}
    {seeTable && <>
      <Grid rows={rows} columns={fields[view === 'overview' ? 'controllers' : view]} link={view === 'commands' ? row =>
        row.kind === 'PTL' && can('execution.read') ? <Link to={href('operator', row.id)}>PTL assignment</Link> : '—' : undefined}/>
      <div className="toolbar">
        <button disabled={cursor === '0'} onClick={() => setCursor('0')}>First page</button>
        <button disabled={rows.length < 100} onClick={() => setCursor(String(rows.at(-1)?.id ?? 0))}>Next page</button>
      </div>
    </>}
  </>
}
