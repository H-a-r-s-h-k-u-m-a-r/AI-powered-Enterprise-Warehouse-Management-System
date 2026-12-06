import { read, request } from './catalog'

export type Value = string | boolean | number | null
export type Fields = Record<string, Value>
export type Status = 'ACTIVE' | 'INACTIVE'
export type MasterRecord = {
  id: string; tenantId: string; itemId: string | null; warehouseId: string | null
  version: string; status: Status; attributes: Fields; updatedAt: string
}
export type MasterPage = { items: MasterRecord[]; page: number; size: number; totalElements: number }
export type TenantChoice = { id: string; code: string; name: string }
export type Field = {
  key: string; label: string; type?: 'boolean' | 'integer' | 'decimal'; required?: boolean
  options?: string[]; reference?: string
}
export type Definition = {
  path: string; title: string; singular: string; group: string; columns: string[]; fields: Field[]
}

const code = { key: 'code', label: 'Code', required: true }
const name = { key: 'name', label: 'Name', required: true }
const description = { key: 'description', label: 'Description' }
const flag = (key: string, label: string): Field => ({ key, label, type: 'boolean' })

export const items: Definition = {
  path: 'items', title: 'Item Master', singular: 'item', group: 'item', columns: ['code', 'name', 'baseUom'],
  fields: [
    { ...code, label: 'SKU' }, { ...name, label: 'Item name' }, description,
    { key: 'externalId', label: 'External item ID' },
    { key: 'categoryId', label: 'Category', reference: 'categories' },
    { key: 'baseUom', label: 'Base unit of measure', required: true },
    flag('lotControlled', 'Lot controlled'), flag('serialControlled', 'Serial controlled'),
    flag('expirationRequired', 'Expiration required'),
    { key: 'shelfLifeDays', label: 'Shelf life in days', type: 'integer' },
    flag('hazmat', 'Hazardous material'), flag('temperatureControlled', 'Temperature controlled'),
    flag('conveyable', 'Conveyable'),
  ],
}

export const categories: Definition = {
  path: 'categories', title: 'Item Categories', singular: 'item category', group: 'item',
  columns: ['code', 'name'], fields: [code, name, description],
}

const ref = (key: string, label: string, reference: string, required = false): Field => ({
  key, label, reference, required,
})
const text = (key: string, label: string, required = false): Field => ({ key, label, required })
const partnerFields = [code, name, ref('addressId', 'Address', 'addresses'), text('contactName', 'Contact name'),
  text('email', 'Email'), text('phone', 'Phone')]

const partners: Definition[] = [
  { path: 'suppliers', title: 'Suppliers', singular: 'supplier', group: 'partner',
    columns: ['code', 'name', 'email'], fields: partnerFields },
  { path: 'customers', title: 'Customers', singular: 'customer', group: 'partner',
    columns: ['code', 'name', 'email'], fields: partnerFields },
  { path: 'stores', title: 'Stores', singular: 'store', group: 'partner',
    columns: ['code', 'name', 'email'], fields: [...partnerFields, ref('customerId', 'Customer', 'customers', true)] },
  { path: 'carriers', title: 'Carriers', singular: 'carrier', group: 'partner',
    columns: ['code', 'name', 'email'], fields: partnerFields },
  { path: 'addresses', title: 'Addresses', singular: 'address', group: 'partner',
    columns: ['code', 'name', 'city', 'countryCode'], fields: [code, name, text('line1', 'Address line 1', true),
      text('line2', 'Address line 2'), text('city', 'City', true), text('region', 'Region'),
      text('postalCode', 'Postal code'), text('countryCode', 'Country code', true)] },
  { path: 'routes', title: 'Routes', singular: 'route', group: 'partner',
    columns: ['code', 'name', 'originAddressId', 'destinationAddressId'],
    fields: [code, name, ref('originAddressId', 'Origin', 'addresses', true),
      ref('destinationAddressId', 'Destination', 'addresses', true), ref('carrierId', 'Carrier', 'carriers')] },
]

const reasons: Definition = {
  path: 'reason-codes', title: 'Reason Codes', singular: 'reason code', group: 'reason',
  columns: ['code', 'name', 'transactionType'],
  fields: [code, name, description, { key: 'transactionType', label: 'Transaction type', required: true,
    options: ['ADJUSTMENT', 'HOLD', 'CANCELLATION', 'SHORT_PICK', 'RECEIVING_DISCREPANCY', 'OTHER'] },
  flag('requiresComment', 'Requires comment')],
}

export const topLevel = [items, categories, ...partners, reasons]
const packageTiers = ['EACH', 'INNER', 'CASE', 'PALLET']
const packageKind: Field = { key: 'kind', label: 'Packaging tier', options: packageTiers, required: true }
const decimal = (key: string, label: string): Field => ({ key, label, type: 'decimal', required: true })

export const itemSections: Definition[] = [
  { path: 'uoms', title: 'Units of measure', singular: 'unit', group: 'item', columns: ['code', 'name', 'baseFactor'],
    fields: [code, name, decimal('baseFactor', 'Base units per unit')] },
  { path: 'packaging', title: 'Packaging', singular: 'packaging tier', group: 'item', columns: ['kind', 'uomId'],
    fields: [packageKind, { key: 'uomId', label: 'Unit of measure', reference: './uoms', required: true }] },
  { path: 'dimensions', title: 'Dimensions', singular: 'dimensions', group: 'item',
    columns: ['kind', 'lengthMm', 'widthMm', 'heightMm', 'weightG'],
    fields: [packageKind, decimal('lengthMm', 'Length (mm)'), decimal('widthMm', 'Width (mm)'),
      decimal('heightMm', 'Height (mm)'), decimal('weightG', 'Weight (g)')] },
  { path: 'barcodes', title: 'Barcodes', singular: 'barcode', group: 'item', columns: ['kind', 'value'],
    fields: [{ key: 'kind', label: 'Barcode type', options: ['UPC', 'EAN', 'OTHER'], required: true },
      { key: 'value', label: 'Barcode', required: true }] },
]
export const warehouseSections: Definition[] = [
  { path: 'assignments', title: 'Warehouse configuration', singular: 'assignment', group: 'warehouse',
    columns: ['pickMode', 'minQuantity', 'maxQuantity'],
    fields: [{ key: 'pickMode', label: 'Pick mode', required: true, options: ['EACH', 'CASE', 'PALLET', 'MIXED'] },
      { key: 'defaultZoneId', label: 'Default zone', reference: '@zones' },
      flag('replenishmentEnabled', 'Replenishment enabled'),
      { ...decimal('minQuantity', 'Minimum quantity'), required: false },
      { ...decimal('maxQuantity', 'Maximum quantity'), required: false },
      { key: 'handlingInstructions', label: 'Handling instructions' }] },
  { path: 'storage-rules', title: 'Storage rules', singular: 'storage rule', group: 'warehouse',
    columns: ['code', 'name', 'handling'],
    fields: [code, name, { key: 'zoneId', label: 'Zone', reference: '@zones' },
      { key: 'handling', label: 'Handling', required: true,
        options: ['STANDARD', 'FRAGILE', 'CHILLED', 'FROZEN', 'HAZMAT'] },
      { ...decimal('minTempC', 'Minimum temperature (°C)'), required: false },
      { ...decimal('maxTempC', 'Maximum temperature (°C)'), required: false },
      { key: 'maxStack', label: 'Maximum stack', type: 'integer' }, flag('hazmatAllowed', 'Hazardous material allowed')] },
]
export const root = '/api/v1/master/tenants'
export const tenantPath = (tenant: string) => root + '/' + tenant

export function listMaster(path: string, page: number,
  filters: { q?: string; status?: string; sort?: string; direction?: string; warehouseContext?: string },
  signal?: AbortSignal) {
  const query = new URLSearchParams({ page: String(page), size: '20' })
  for (const [key, value] of Object.entries(filters)) if (value) query.set(key, value)
  return read<MasterPage>(path + '?' + query, signal)
}

export function itemUrl(tenant: string, id?: string, warehouse?: string) {
  const query = new URLSearchParams({ tenant })
  if (warehouse) query.set('warehouse', warehouse)
  return '/master/items' + (id ? '/' + id : '') + '?' + query
}

export async function saveMaster(path: string, status: Status, attributes: Fields, record?: MasterRecord) {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  if (record) headers['If-Match'] = '"' + record.version + '"'
  const response = await request(record ? path + '/' + record.id : path, {
    method: record ? 'PUT' : 'POST', headers, body: JSON.stringify({ status, attributes }),
  })
  return response.json() as Promise<MasterRecord>
}

export function deactivateMaster(path: string, record: MasterRecord) {
  return request(path + '/' + record.id, { method: 'DELETE', headers: { 'If-Match': '"' + record.version + '"' } })
}
