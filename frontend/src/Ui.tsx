const paths = {
  brand: 'M12 3 3.5 7.8 12 12.5l8.5-4.7L12 3Zm-8.5 9 8.5 4.8 8.5-4.8m-17 4.1 8.5 4.8 8.5-4.8',
  overview: 'M3 3h7v7H3zm11 0h7v7h-7zm-11 11h7v7H3zm11 0h7v7h-7z',
  catalog: 'M3 7h7l2 2h9v10H3zM3 7V5h7l2 2h7',
  warehouse: 'M3 10 12 4l9 6v10H3Zm4 10v-7h10v7m-7-5h4m-4 3h4',
  box: 'M3.5 7 12 3l8.5 4v10L12 21l-8.5-4ZM4 7.5l8 4 8-4m-8 4V21m-4-16 8 4',
  inbound: 'M4 16v4h16v-4M12 3v12m-4-4 4 4 4-4',
  outbound: 'M4 16v4h16v-4M12 15V3m-4 4 4-4 4 4',
  inventory: 'M4 4h16v16H4Zm0 5h16M9 4v5m-2 5h4m-4 3h7',
  waves: 'M3 6c3 0 3 3 6 3s3-3 6-3 3 3 6 3M3 12c3 0 3 3 6 3s3-3 6-3 3 3 6 3M3 18c3 0 3 3 6 3s3-3 6-3 3 3 6 3',
  tasks: 'M8 5H5v16h14V5h-3m-8 0V3h8v4H8zm0 9 2 2 5-5',
  truck: 'M3 6h11v11H3zm11 4h4l3 3v4h-7M7 19h0m11 0h0',
  terminal: 'M3 5h18v14H3zm4 4 3 3-3 3m6 0h4',
  integration: 'M4 8h16m-4-4 4 4-4 4m4 4H4m4-4-4 4 4 4',
  automation: 'M5 8h14v12H5zM12 4v4M3 12H1m22 0h-2m-12 1h.01m6 0h.01M9 17h6',
  book: 'M3 5h6l3 2 3-2h6v15h-6l-3 2-3-2H3zm9 2v15',
  database: 'M4 6c0-2 16-2 16 0s-16 2-16 0Zm0 0v12c0 2 16 2 16 0V6M4 12c0 2 16 2 16 0',
  support: 'M4 13v-2a8 8 0 0 1 16 0v2m-16 0h3v5H4zm13 0h3v5h-3zm3 5v2h-5',
  recovery: 'M4 11a8 8 0 1 1 2 6m-2-6V5m0 6h6m2-3v5l3 2',
  chart: 'M4 4v16h16M7 15l4-5 4 3 5-7',
  shield: 'm12 3 8 3v6c0 4-3 7-8 9-5-2-8-5-8-9V6zm-3 9 2 2 4-4',
  history: 'M6 3h10l3 3v15H6Zm3 8h7m-7 4h7m-7 3h4',
  settings: 'M4 7h16M4 12h16M4 17h16M8 5v4m8 1v4m-6 1v4',
  spark: 'm12 2 1.8 6.2L20 10l-6.2 1.8L12 18l-1.8-6.2L4 10l6.2-1.8zM19 15v6m-3-3h6',
  menu: 'M4 6h16M4 12h16M4 18h16',
  close: 'm6 6 12 12M6 18 18 6',
  panel: 'M3 5h18v14H3zm6 0v14',
  arrow: 'M4 12h15m-5-5 5 5-5 5',
  external: 'M13 5h6v6m0-6-9 9m7-1v6H5V7h6',
  logout: 'M11 4H5v16h6m3-12 4 4-4 4m4-4H9',
  lock: 'M5 11h14v10H5zm3 0V7a4 4 0 0 1 8 0v4m-4 4v2',
} as const

export type IconName = keyof typeof paths

export function Icon({ name, size = 18 }: { name: IconName; size?: number }) {
  return <svg aria-hidden="true" focusable="false" width={size} height={size} viewBox="0 0 24 24"
    fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
    <path d={paths[name]} />
  </svg>
}

export function Brand() {
  return <span className="brand"><span className="brand-mark"><Icon name="brand" size={21} /></span>WarehouseOS</span>
}

const positive = /^(ACTIVE|AVAILABLE|ACKNOWLEDGED|APPROVED|COMPLETED?|CONFIRMED|DELIVERED|DISPATCHED|ENABLED|HEALTHY|ONLINE|PACKED|PASSED|RECEIVED|SHIPPED|SUCCEEDED|UP)$/
const pending = /^(PENDING(?:_.*)?|WAITING(?:_.*)?|QUEUED|ON_HOLD|HOLD|RETRY(?:_.*)?|QUARANTINE(?:D)?|DEGRADED)$/
const negative = /^(FAILED|ERROR|REJECTED|CANCELLED|BLOCKED|OFFLINE|DISABLED|STALE|INVALID|EXCEPTION|TIMED_OUT)$/

export function StatusBadge({ value }: { value: string }) {
  const state = value.toUpperCase().replaceAll(' ', '_')
  const tone = positive.test(state) ? 'success' : pending.test(state) ? 'warning'
    : negative.test(state) ? 'error' : /^(OPEN|RUNNING|IN_PROGRESS|PLANNED|STAGED|RELEASED)$/.test(state) ? 'progress' : 'neutral'
  return <span className="status-badge" data-tone={tone}>{value}</span>
}

export function isStatusField(field: string) {
  return /(?:^|_)(?:status|state)$|(?:Status|State)$/.test(field)
}
