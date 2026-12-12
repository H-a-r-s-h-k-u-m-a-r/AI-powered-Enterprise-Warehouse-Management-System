import { randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { chromium, expect as playwrightExpect, request } from '@playwright/test'
import { isNgrokDemoOrigin, isPublicDemoOrigin, ngrokBrowserArgs } from './public-demo-origin.mjs'

const origin = process.env.WAREHOUSE_E2E_URL
if (!isPublicDemoOrigin(origin)) {
  throw new Error('This verification requires the isolated public HTTPS demo origin.')
}
const ngrok = isNgrokDemoOrigin(origin)
const tunnelHeaders = ngrok ? { 'ngrok-skip-browser-warning': '1' } : {}
const expect = ngrok ? playwrightExpect.configure({ timeout: 30_000 }) : playwrightExpect

const browser = await chromium.launch({
  channel: 'msedge',
  args: ngrokBrowserArgs(origin, process.env.WAREHOUSE_E2E_NGROK_IPV4),
})

async function openDemoPage(page, target) {
  const attempts = ngrok ? 4 : 1
  for (let attempt = 1; attempt <= attempts; attempt++) {
    try {
      const response = await page.goto(target, { waitUntil: 'domcontentloaded', timeout: 25_000 })
      if (attempt === attempts || ![502, 503, 504].includes(response?.status())) return
    } catch (failure) {
      const transient = /net::ERR_(?:CONNECTION_(?:CLOSED|RESET|TIMED_OUT)|TIMED_OUT|HTTP2_PROTOCOL_ERROR)/.test(failure.message)
      if (attempt === attempts || !transient) throw failure
    }
    console.log('Retrying read-only navigation after a transient ngrok connection failure.')
    await delay(attempt * 1250)
  }
}

if (process.argv.includes('--verify-landing')) {
  try {
    const page = await browser.newPage({ viewport: { width: 1280, height: 800 }, extraHTTPHeaders: tunnelHeaders })
    await page.emulateMedia({ colorScheme: 'dark' })
    await openDemoPage(page, origin)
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
  const session = await browser.newContext({ baseURL: origin, extraHTTPHeaders: tunnelHeaders })
  const page = await session.newPage()
  const signInButton = page.getByRole('button', { name: 'Sign in with Keycloak' })
  for (let attempt = 1; attempt <= (ngrok ? 3 : 1); attempt++) {
    await openDemoPage(page, '/catalog')
    try {
      await signInButton.waitFor({ state: 'visible', timeout: 22_000 })
      break
    } catch (failure) {
      if (!ngrok || attempt === 3 || failure.name !== 'TimeoutError') throw failure
      console.log('Reloading the sign-in shell after a slow ngrok response.')
    }
  }
  await signInButton.click()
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
  const api = await request.newContext({ baseURL: origin, extraHTTPHeaders: { ...tunnelHeaders, Authorization: authorization } })
  return { api, identity, page, session }
}

async function captureTraining(page, scope, shipment) {
  const folder = process.env.WAREHOUSE_E2E_TRAINING_SCREENSHOTS
  if (!folder) throw new Error('Set the protected training screenshot directory.')
  const screens = [
    ['overview', '/overview', /Warehouse overview/i],
    ['administration', '/administration/settings', /Enterprise Administration|Effective Configuration/i],
    ['roles', '/access/roles', /^Roles$/i],
    ['catalog', '/catalog', /Catalog|Tenant/i],
    ['items', '/master/items', /Item/i],
    ['purchase-orders', '/inbound/purchase-orders', /Purchase Orders/i],
    ['receiving', '/inbound/receipts', /Receiving Workbench/i],
    ['inventory', '/inventory/summary', /Inventory Summary/i],
    ['outbound', '/outbound/orders', /Order/i],
    ['wave-planner', '/outbound/waves/planner', /Wave Planner/i],
    ['picking', '/execution/picking', /Picking Workbench/i],
    ['shipping', '/shipping/shipments', /Shipment Planner/i],
    ['jobs', '/console/jobs', /Job Definitions/i],
    ['deliveries', '/integrator/deliveries', /Outbound Transactions/i],
    ['automation', '/automation', /Automation Console/i],
    ['workbench', '/copilot/sql', /AI SQL Workbench/i],
    ['recovery', '/support/recovery', /Recovery/i],
    ['support-evidence', '/support', /AI Support Engineer/i],
    ['intelligence', '/intelligence/datasets', /AI Intelligence/i],
  ]
  if (shipment) screens.unshift(['shipment-confirmed', '/shipping/shipment-details', /Shipment Details/i])
  for (const [name, path, title] of screens) {
    try {
      const record = name === 'shipment-confirmed' ? '&record=' + shipment.id : ''
      await openDemoPage(page, path + scope + record)
      await page.getByRole('heading', { name: title }).first().waitFor({ state: 'visible', timeout: 15_000 })
      if (name === 'shipment-confirmed') {
        await expect(page.locator('main').getByText(/CONFIRMED/i).first()).toBeVisible()
      }
      await page.screenshot({ path: join(folder, name + '.png'), animations: 'disabled', timeout: 8000 })
      console.log('Captured synthetic warehouse screen ' + name + '.')
      if (name === 'shipment-confirmed') {
        await page.getByRole('button', { name: 'AI Copilot', exact: true }).click()
        const assistant = page.getByLabel('AI Copilot', { exact: true })
        await assistant.getByLabel('Ask the Copilot').fill('show shipment #' + shipment.id)
        await assistant.getByRole('button', { name: 'Send question' }).click()
        await expect(assistant.getByText(shipment.code, { exact: true }).first()).toBeVisible()
        await page.screenshot({ path: join(folder, 'copilot.png'), animations: 'disabled', timeout: 8000 })
        console.log('Captured signed Copilot shipment evidence.')
      }
      if (name === 'workbench') {
        await page.getByLabel('PostgreSQL query').fill('SELECT code, status FROM diagnostics.shipment_progress ORDER BY id LIMIT 10')
        await page.getByRole('button', { name: 'Validate SQL', exact: true }).click()
        await page.getByRole('button', { name: 'Execute read-only query', exact: true }).click()
        await expect(page.getByLabel('Query results').getByText('BROWSER-SHIP', { exact: true })).toBeVisible()
        await page.screenshot({ path: join(folder, 'workbench-result.png'), animations: 'disabled', timeout: 8000 })
        console.log('Captured signed read-only Workbench query results.')
      }
    } catch {
      console.log('One or more captures unavailable for ' + name + '. Review the captured files.')
    }
  }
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
  const restored = process.argv.includes('--restore-reviewer')
  const existing = restored || process.argv.includes('--verify-existing')
  const excluded = existing ? warehouses.find(row => row.code === 'REVIEW-DENIED')
    : await ok(api, 'post', warehousing, { code: 'REVIEW-DENIED', name: 'Synthetic scope probe' })
  const otherTenant = existing ? (await list(base + 'tenants')).find(row => row.name === 'WarehouseOS synthetic isolation probe')
    : await ok(api, 'post', base + 'tenants', {
      code: 'DEMO_' + randomUUID().slice(0, 8).toUpperCase(), name: 'WarehouseOS synthetic isolation probe',
    })
  const iam = base + 'iam/'
  if (!existing || restored) {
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
  await openDemoPage(page, '/master/items' + query)
  await expect(page.getByText('LIVE-SKU', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Add item', exact: true })).toHaveCount(0)
  if (screenshots) await page.screenshot({ path: join(screenshots, 'reviewer-item-master.png') })
  await openDemoPage(page, '/inbound/purchase-orders' + query)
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
  if (existing && process.env.WAREHOUSE_E2E_TRAINING_SCREENSHOTS) {
    try {
      const shipments = await list(base + 'shipping/tenants/' + tenant.id + '/warehouses/' + warehouse.id + '/shipments?q=BROWSER-SHIP')
      await captureTraining(operator.page, query,
        shipments.find(row => row.code === 'BROWSER-SHIP' && row.status === 'CONFIRMED'))
    } catch {
      console.log('Optional training capture could not read scoped shipment evidence.')
    }
  }
} finally {
  for (const actor of signedIn) {
    await actor.api.dispose()
    await actor.session.close()
  }
  await browser.close()
}
