import { randomUUID } from 'node:crypto'
import { expect, test } from '@playwright/test'

function fixture() {
  return 'E2E_' + randomUUID().slice(0, 8).toUpperCase()
}

function row(page, code) {
  return page.getByRole('row').filter({ has: page.getByRole('cell', { name: code, exact: true }) })
}

async function openChild(page, code, name) {
  await row(page, code).getByRole('button', { name: 'Open ' + name.toLowerCase() }).click()
  await expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
}

async function removeFixtures(request, records) {
  for (const itemPath of records.reverse()) {
    const response = await request.delete(itemPath)
    expect([204, 404], itemPath).toContain(response.status())
  }
}

test('creates the hierarchy and manages a location through the browser', async ({ page, request }) => {
  const records = []
  const key = fixture()

  async function add(kind, code, name) {
    await page.getByRole('button', { name: '+ Add ' + kind, exact: true }).click()
    const editor = page.getByRole('form', { name: 'Add ' + kind })
    await editor.getByLabel('Code', { exact: true }).fill(code)
    await editor.getByLabel('Name', { exact: true }).fill(name)
    const saved = page.waitForResponse(response => response.request().method() === 'POST'
      && new URL(response.url()).pathname.startsWith('/api/v1/'))
    await editor.getByRole('button', { name: 'Save', exact: true }).click()
    const response = await saved
    expect(response.status(), await response.text()).toBe(201)
    const result = await response.json()
    records.push(new URL(response.url()).pathname + '/' + result.id)
    await expect(row(page, code)).toContainText(name)
  }

  try {
    await page.goto('/')
    await expect(page.getByRole('heading', { name: 'Tenants', exact: true })).toBeVisible()
    await add('tenant', key, 'Browser test tenant')
    await openChild(page, key, 'Companies')
    await add('company', 'COMPANY', 'Browser test company')
    await openChild(page, 'COMPANY', 'Warehouses')
    await add('warehouse', 'NORTH', 'North warehouse')
    await openChild(page, 'NORTH', 'Zones')
    await add('zone', 'PICK', 'Picking area')
    await openChild(page, 'PICK', 'Locations')

    await page.getByRole('button', { name: '+ Add location', exact: true }).click()
    const invalidForm = page.getByRole('form', { name: 'Add location' })
    await invalidForm.getByLabel('Code', { exact: true }).fill('INVALID CODE')
    await invalidForm.getByLabel('Name', { exact: true }).fill('Location')
    await invalidForm.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(invalidForm.getByRole('alert')).toHaveText('Check the supplied fields.')
    await expect(invalidForm.getByLabel('Code', { exact: true })).toHaveAttribute('aria-invalid', 'true')
    await invalidForm.getByRole('button', { name: 'Cancel' }).click()

    await add('location', 'A01', 'Aisle 01')
    await row(page, 'A01').getByRole('button', { name: 'Edit A01' }).click()
    const editor = page.getByRole('form', { name: 'Edit location' })
    await editor.getByLabel('Name', { exact: true }).fill('Aisle 01 reserve')
    await editor.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(row(page, 'A01')).toContainText('Aisle 01 reserve')

    await page.setViewportSize({ width: 390, height: 844 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
    await row(page, 'A01').getByRole('button', { name: 'Delete A01' }).click()
    await page.getByRole('button', { name: 'Confirm delete' }).click()
    await expect(page.getByText('No locations in this scope yet.')).toBeVisible()
  } finally {
    await removeFixtures(request, records)
  }
})

test('moves between warehouse pages backed by PostgreSQL', async ({ page, request }) => {
  const records = []
  const key = fixture()

  async function create(path, code, name) {
    const response = await request.post(path, { data: { code, name } })
    expect(response.status(), await response.text()).toBe(201)
    const result = await response.json()
    records.push(path + '/' + result.id)
    return result.id
  }

  try {
    const tenantId = await create('/api/v1/tenants', key, 'Pagination tenant')
    const companyId = await create('/api/v1/tenants/' + tenantId + '/companies', 'COMPANY', 'Pagination company')
    for (let index = 1; index <= 21; index++) {
      const code = 'WAREHOUSE_' + String(index).padStart(2, '0')
      await create('/api/v1/companies/' + companyId + '/warehouses', code, 'Warehouse ' + index)
    }
    await page.goto('/')
    await openChild(page, key, 'Companies')
    await openChild(page, 'COMPANY', 'Warehouses')
    await expect(row(page, 'WAREHOUSE_01')).toBeVisible()
    await expect(row(page, 'WAREHOUSE_21')).toHaveCount(0)
    await page.getByRole('button', { name: 'Next', exact: true }).click()
    await expect(row(page, 'WAREHOUSE_21')).toBeVisible()
    await expect(page.getByText('Page 2 of 2')).toBeVisible()
    await page.getByRole('button', { name: 'Previous', exact: true }).click()
    await expect(row(page, 'WAREHOUSE_01')).toBeVisible()
  } finally {
    await removeFixtures(request, records)
  }
})
