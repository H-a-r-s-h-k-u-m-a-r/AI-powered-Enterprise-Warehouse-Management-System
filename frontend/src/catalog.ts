import { oidc, tokenForRequest } from './auth'

export type CatalogItem = { id: string; code: string; name: string; version: string }
export type CatalogWrite = Pick<CatalogItem, 'code' | 'name'>
export type CatalogPage = {
  items: CatalogItem[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

type Problem = { detail?: string; errors?: Record<string, string> }

export class CatalogError extends Error {
  constructor(message: string, readonly fields: Record<string, string> = {}) {
    super(message)
  }
}

export async function request(path: string, options?: RequestInit) {
  const headers = new Headers(options?.headers)
  headers.set('Authorization', 'Bearer ' + await tokenForRequest())
  const response = await fetch(path, { ...options, headers })
  if (response.status === 401) oidc.clearToken()
  if (!response.ok) {
    const problem: Problem | null = await response.json().catch(() => null)
    throw new CatalogError(problem?.detail ?? `Request failed (HTTP ${response.status}).`, problem?.errors)
  }
  return response
}

export async function read<Item>(path: string, signal?: AbortSignal): Promise<Item> {
  const response = await request(path, { signal, cache: 'no-store' })
  return response.json()
}

export async function send<Item>(path: string, method: 'POST' | 'PUT', input: object): Promise<Item> {
  const response = await request(path, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  })
  return response.json()
}

export async function loadCatalog(path: string, page: number, signal: AbortSignal): Promise<CatalogPage> {
  const response = await request(`${path}?page=${page}&size=20`, { signal, cache: 'no-store' })
  return response.json()
}

export async function saveItem(path: string, item: CatalogWrite, record?: CatalogItem) {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  if (record) headers['If-Match'] = '"' + record.version + '"'
  await request(record ? path + '/' + record.id : path, {
    method: record ? 'PUT' : 'POST',
    headers,
    body: JSON.stringify(item),
  })
}

export async function deleteItem(path: string, id: string) {
  await request(`${path}/${id}`, { method: 'DELETE' })
}
