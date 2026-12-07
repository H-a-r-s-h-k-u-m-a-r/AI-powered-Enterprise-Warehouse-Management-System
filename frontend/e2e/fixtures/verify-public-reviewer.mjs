import { randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { chromium, expect, request } from '@playwright/test'
import { isNgrokDemoOrigin, isPublicDemoOrigin } from './public-demo-origin.mjs'

const origin = process.env.WAREHOUSE_E2E_URL
if (!isPublicDemoOrigin(origin)) {
  throw new Error('This verification requires the isolated public HTTPS demo origin.')
}
const ngrok = isNgrokDemoOrigin(origin)

async function openPublicDemo(page, url) {
  await page.goto(url)
  if (ngrok) {
    const visit = page.getByText(/^Visit Site$/i)
    if (await visit.isVisible()) {
      await visit.click()
      console.log('A fresh Edge session displayed the ngrok browser warning. The Visit Site button opened WarehouseOS.')
    }
  }
}

const browser = await chromium.launch({ channel: 'msedge' })
if (process.argv.includes('--verify-landing')) {
  try {
    const page = await browser.newPage({ viewport: { width: 1280, height: 800 } })
    await page.emulateMedia({ colorScheme: 'dark' })
    await openPublicDemo(page, origin)
    await expect(page.locator('html')).toHaveCSS('color-scheme', 'light')
    const credentials = page.getByRole('region', { name: 'Demo credentials' })
    await expect(credentials).toBeVisible()
    const displayed = await credentials.locator('dd').allTextContents()
    if (displayed.length !== 2 || displayed[0] !== process.env.WAREHOUSE_E2E_VIEWER_USERNAME
      || displayed[1] !== process.env.WAREHOUSE_E2E_VIEWER_PASSWORD) {
      throw new Error('The public landing credentials differ from the verified reviewer.')
    }
    await expect(page.getByRole('img', { name: /synthetic warehouse in the application/ })).toBeVisible()
    console.log('The public landing shows the verified disposable reviewer account.')
  } finally {
    await browser.close()
  }
  process.exit(0)
}

async function signIn(username, password) {
  const session = await browser.newContext({ baseURL: origin })
  const page = await session.newPage()
  await openPublicDemo(page, '/catalog')
  await page.getByRole('button', { name: 'Sign in with Keycloak' }).click()
  await page.locator('#username').fill(username)
  try { await page.locator('#password').fill(password) }
  catch { throw new Error('Could not enter the isolated demo credential.') }
  const signed = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/me'
    && response.request().method() === 'GET')
  await page.locator('#kc-login').click()
  const response = await signed
  expect(response.status()).toBe(200)
  const identity = await response.json()
  expect(identity.testDatabase, 'Demo verification requires the isolated test database').toBe(true)
  const authorization = await response.request().headerValue('Authorization')
  const headers = { Authorization: authorization }
  if (ngrok) headers['ngrok-skip-browser-warning'] = '1'
  const api = await request.newContext({ baseURL: origin, extraHTTPHeaders: headers })
  return { api, identity, page, session }
}

const signedIn = []
try {
  const operator = await signIn(process.env.WAREHOUSE_E2E_USERNAME, process.env.WAREHOUSE_E2E_PASSWORD)
  signedIn.push(operator)
  async function ok(api, method, url, payload) {
    const response = await api[method](url, payload === undefined ? undefined : { data: payload })
    if (!response.ok()) throw new Error(`${method.toUpperCase()} ${url} returned ${response.status()}`)
    return response.json()
  }
  const api = operator.api
  const list = async url => (await ok(api, 'get', url)).items
  const base = '/api/v1/'
  const tenant = (await list(base + 'tenants')).find(item => item.code === process.env.WAREHOUSE_DEMO_TENANT_CODE)
  if (!tenant || !tenant.name.startsWith('WarehouseOS synthetic demo ')) throw new Error('Synthetic tenant missing.')
  const company = (await list(base + 'tenants/' + tenant.id + '/companies')).find(row => row.code === 'CO')
  const warehousing = base + 'companies/' + company.id + '/warehouses'
  const warehouses = await list(warehousing)
  const warehouse = warehouses.find(row => row.code === 'WH')
  const existing = process.argv.includes('--verify-existing')
  const excluded = existing ? warehouses.find(row => row.code === 'REVIEW-DENIED')
    : await ok(api, 'post', warehousing, { code: 'REVIEW-DENIED', name: 'Synthetic scope probe' })
  const otherTenant = existing ? (await list(base + 'tenants')).find(row => row.name === 'WarehouseOS synthetic isolation probe')
    : await ok(api, 'post', base + 'tenants', {
      code: 'DEMO_' + randomUUID().slice(0, 8).toUpperCase(), name: 'WarehouseOS synthetic isolation probe',
    })
  const iam = base + 'iam/'
  if (!existing) {
    const viewer = await ok(api, 'post', iam + 'users', {
      subject: process.env.WAREHOUSE_E2E_VIEWER_SUBJECT, displayName: 'Synthetic reviewer',
    })
    const role = (await list(iam + 'roles?q=WAREHOUSE_VIEWER')).find(item => item.code === 'WAREHOUSE_VIEWER')
    await ok(api, 'post', iam + 'users/' + viewer.id + '/grants', { roleId: role.id, warehouseId: warehouse.id })
  }

  const reviewer = await signIn(process.env.WAREHOUSE_E2E_VIEWER_USERNAME, process.env.WAREHOUSE_E2E_VIEWER_PASSWORD)
  signedIn.push(reviewer)
  expect(reviewer.identity.grants.map(grant => grant.permission)).toContain('catalog.read')
  expect(reviewer.identity.grants.every(grant => grant.tenantId === tenant.id && grant.warehouseId === warehouse.id))
    .toBe(true)
  expect((await reviewer.api.get(iam + 'permissions')).status()).toBe(403)
  expect((await reviewer.api.get(base + 'warehouses/' + excluded.id + '/zones')).status()).toBe(403)
  expect((await reviewer.api.get(base + 'tenants/' + otherTenant.id + '/companies')).status()).toBe(403)
  const itemUrl = base + 'master/tenants/' + tenant.id + '/items?warehouseContext=' + warehouse.id
  expect((await ok(reviewer.api, 'get', itemUrl)).items.map(item => item.attributes.code)).toContain('LIVE-SKU')
  const attempt = await reviewer.api.post(base + 'master/tenants/' + tenant.id + '/items', {
    data: { status: 'ACTIVE', attributes: { code: 'DENIED-PUBLIC-WRITE', name: 'Write denial probe', baseUom: 'EA' } },
  })
  expect(attempt.status()).toBe(403)
  const { page } = reviewer
  const query = '?tenant=' + tenant.id + '&warehouse=' + warehouse.id
  const screenshots = process.env.WAREHOUSE_DEMO_SCREENSHOTS
  await page.goto('/master/items' + query)
  await expect(page.getByText('LIVE-SKU', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Add item', exact: true })).toHaveCount(0)
  if (screenshots) await page.screenshot({ path: join(screenshots, 'reviewer-item-master.png') })
  await page.goto('/inbound/purchase-orders' + query)
  await expect(page.getByText('DEMO-INCOMING', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Create purchase order', exact: true })).toHaveCount(0)
  if (screenshots) await page.screenshot({ path: join(screenshots, 'reviewer-purchase-orders.png') })
  console.log('External HTTPS Edge verified the reviewer, signed warehouse data and administration and scope denials.')
  if (ngrok && existing) {
    await page.getByRole('button', { name: 'Sign out', exact: true }).click()
    await page.waitForURL(url => url.origin === origin && url.pathname === '/login')
    await expect(page.getByRole('button', { name: 'Sign in with Keycloak' })).toBeVisible()
    console.log('Keycloak logout returned the reviewer to the same public origin.')
  }
} finally {
  for (const actor of signedIn) {
    await actor.api.dispose()
    await actor.session.close()
  }
  await browser.close()
}
