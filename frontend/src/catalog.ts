export type CatalogItem = { id: string; code: string; name: string }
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

async function request(path: string, options?: RequestInit) {
  const response = await fetch(path, options)
  if (!response.ok) {
    const problem: Problem | null = await response.json().catch(() => null)
    throw new CatalogError(problem?.detail ?? `Request failed (HTTP ${response.status}).`, problem?.errors)
  }
  return response
}

export async function loadCatalog(path: string, page: number, signal: AbortSignal): Promise<CatalogPage> {
  const response = await request(`${path}?page=${page}&size=20`, { signal, cache: 'no-store' })
  return response.json()
}

export async function saveItem(path: string, item: CatalogWrite, id?: string) {
  await request(id ? `${path}/${id}` : path, {
    method: id ? 'PUT' : 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(item),
  })
}

export async function deleteItem(path: string, id: string) {
  await request(`${path}/${id}`, { method: 'DELETE' })
}
