import { randomUUID } from 'node:crypto'
import { expect, request as apiRequest, test as base } from '@playwright/test'
import { startMixedWorkload } from './fixtures/mixed-workload.mjs'
import { isNgrokDemoOrigin } from './fixtures/public-demo-origin.mjs'

async function signIn(page, username, password) {
  await page.goto('/catalog')
  await expect(page.getByRole('heading', { name: 'Sign in to WarehouseOS' })).toBeVisible()
  await page.getByRole('button', { name: 'Sign in with Keycloak' }).click()
  const usernameField = page.locator('#username')
  const passwordField = page.locator('#password')
  await expect(usernameField).toBeVisible()
  await expect(passwordField).toBeVisible()
  await usernameField.fill(username)
  try { await passwordField.fill(password) }
  catch { throw new Error('The Keycloak password field could not be filled.') }
  const session = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/me'
    && response.request().method() === 'GET')
  await page.locator('#kc-login').click()
  const response = await session
  expect(response.status()).toBe(200)
  expect((await response.json()).testDatabase, 'Browser tests require warehouse_os_test').toBe(true)
  return response
}

const test = base.extend({
  protectedApi: async ({ page, baseURL }, use) => {
    const response = await signIn(page, process.env.WAREHOUSE_E2E_USERNAME, process.env.WAREHOUSE_E2E_PASSWORD)
    const authorization = process.env.WAREHOUSE_TEST_ADMIN_TOKEN
      ? 'Bearer ' + process.env.WAREHOUSE_TEST_ADMIN_TOKEN
      : await response.request().headerValue('Authorization')
    if (!authorization) throw new Error('Authenticated browser request is missing its bearer token.')
    const headers = { Authorization: authorization }
    if (isNgrokDemoOrigin(baseURL)) headers['ngrok-skip-browser-warning'] = '1'
    const authenticated = await apiRequest.newContext({ baseURL, extraHTTPHeaders: headers })
    try {
      const fixtureSession = await authenticated.get('/api/v1/me')
      expect(fixtureSession.status()).toBe(200)
      expect((await fixtureSession.json()).testDatabase, 'Fixture API must use warehouse_os_test').toBe(true)
      await use(authenticated)
    }
    finally { await authenticated.dispose() }
  },
  viewerCatalog: [async ({ browser, baseURL, protectedApi }, use) => {
    const context = await browser.newContext({ baseURL })
    const catalog = { context, records: [], grantPath: undefined }
    try {
      await use(catalog)
    } finally {
      try {
        if (catalog.grantPath) expect((await protectedApi.delete(catalog.grantPath)).status()).toBe(204)
        await removeFixtures(protectedApi, catalog.records)
      } finally { await context.close() }
    }
  }, { timeout: 120_000 }],
  mixedWorkload: async ({ protectedApi, baseURL }, use) => {
    let workload
    try {
      await use(async (tenant, warehouse) => {
        workload = await startMixedWorkload(protectedApi, baseURL, tenant, warehouse)
        return workload
      })
    } finally { await workload?.finish() }
  },
})

function fixture() {
  return 'E2E_' + randomUUID().slice(0, 8).toUpperCase()
}

function row(page, code) {
  return page.getByRole('row').filter({ has: page.getByRole('cell', { name: code, exact: true }) })
}

test('presents the public landing and protected workspace at desktop and mobile widths', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Warehouse operations from dock to dispatch' })).toBeVisible()
  await expect(page.getByRole('img', { name: /synthetic warehouse in the application/ })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Demo credentials' })).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'GitHub', exact: true })).toHaveAttribute(
    'href', /github\.com\/H-a-r-s-h-k-u-m-a-r\/AI-powered-Enterprise-Warehouse-Management-System$/)
  const screenshots = process.env.WAREHOUSE_UI_SCREENSHOTS
  if (screenshots) {
    await page.evaluate(() => document.fonts.ready)
    await page.screenshot({ path: screenshots + '/landing.png', fullPage: true })
  }
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.getByRole('link', { name: 'Open live demo' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  await page.getByRole('link', { name: 'Open live demo' }).click()
  await expect(page.getByRole('heading', { name: 'Sign in to WarehouseOS' })).toBeVisible()
  if (process.env.WAREHOUSE_UI_VERIFY_THEME === 'true') {
    await page.setViewportSize({ width: 1280, height: 800 })
    await page.getByRole('button', { name: 'Sign in with Keycloak' }).click()
    await expect(page.locator('#username')).toBeVisible()
    await expect(page.locator('link[href*="warehouseos.css"]')).toHaveCount(1)
    await expect(page.locator('#keycloak-bg')).toHaveCSS('background-color', 'rgb(245, 247, 250)')
    await expect(page.locator('#kc-header-wrapper')).toHaveCSS('color', 'rgb(25, 38, 58)')
    const loginCard = await page.locator('.pf-v5-c-login__main').boundingBox()
    expect(loginCard?.width).toBeGreaterThan(340)
    if (screenshots) {
      await page.evaluate(() => document.fonts.ready)
      await page.screenshot({ path: screenshots + '/keycloak-login.png' })
    }
  }
})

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

async function createFixture(request, records, path, code, name) {
  const response = await request.post(path, { data: { code, name } })
  expect(response.status()).toBe(201)
  const result = await response.json()
  records.push(path + '/' + result.id)
  return result.id
}

test('creates the hierarchy and manages a location through the browser', async ({ page, protectedApi: request }) => {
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
    expect(response.status()).toBe(201)
    const created = response.headers().location
    expect(created).toBeTruthy()
    records.push(new URL(created, response.url()).pathname)
    await expect(row(page, code)).toContainText(name)
  }

  try {
    await expect(page.getByRole('heading', { name: 'Tenants', exact: true })).toBeVisible()
    await add('tenant', key, 'Browser test tenant')
    await openChild(page, key, 'Companies')
    await add('company', 'COMPANY', 'Browser test company')
    await openChild(page, 'COMPANY', 'Warehouses')
    await add('warehouse', 'NORTH', 'North warehouse')
    await page.getByRole('navigation', { name: 'Application', exact: true })
      .getByRole('link', { name: 'Warehouses', exact: true }).click()
    await expect(page.getByRole('heading', { name: 'Select a warehouse' })).toBeVisible()
    await page.getByRole('row').filter({ hasText: 'Browser test tenant' })
      .getByRole('link', { name: 'Open zones' }).click()
    await expect(page.getByRole('heading', { name: 'Zones', exact: true })).toBeVisible()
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

test('moves between warehouse pages backed by PostgreSQL', async ({ page, protectedApi: request }) => {
  const records = []
  const key = fixture()

  try {
    const tenantId = await createFixture(request, records, '/api/v1/tenants', key, 'Pagination tenant')
    const companyId = await createFixture(request, records, '/api/v1/tenants/' + tenantId + '/companies',
      'COMPANY', 'Pagination company')
    for (let index = 1; index <= 21; index++) {
      const code = 'WAREHOUSE_' + String(index).padStart(2, '0')
      await createFixture(request, records, '/api/v1/companies/' + companyId + '/warehouses',
        code, 'Warehouse ' + index)
    }
    await page.reload()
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

test('opens IAM and audit pages and protects routes after logout', async ({ page, protectedApi }) => {
  expect((await protectedApi.get('/api/v1/iam/permissions')).ok()).toBe(true)
  const link = page.getByRole('link', { name: 'Identity and access' })
  let refreshSession
  if (process.env.WAREHOUSE_E2E_VERIFY_REFRESH === 'true') {
    await expect(page.getByRole('heading', { name: 'Tenants', exact: true })).toBeVisible()
    await page.waitForTimeout(8_000)
    const refresh = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/token')
      && new URLSearchParams(response.request().postData() ?? '').get('grant_type') === 'refresh_token')
    await link.click()
    const response = await refresh
    expect(response.status()).toBe(200)
    refreshSession = { endpoint: response.url(), token: (await response.json()).refresh_token }
  } else {
    await link.click()
  }
  await expect(page.getByRole('heading', { name: 'Users', exact: true })).toBeVisible()

  const subject = process.env.WAREHOUSE_E2E_ONBOARDING_SUBJECT
  if (subject) {
    const enrolled = page.getByRole('row').filter({ has: page.getByRole('cell', { name: subject, exact: true }) })
    const users = await (await protectedApi.get('/api/v1/iam/users?size=100')).json()
    if (!users.items.some(user => user.subject === subject)) {
      await page.getByRole('button', { name: 'Add user', exact: true }).click()
      await page.getByLabel('Keycloak subject').fill(subject)
      await page.getByLabel('Display name').fill('Browser enrolled identity')
      await page.getByRole('button', { name: 'Save user' }).click()
    }
    await expect(enrolled).toBeVisible()
    await enrolled.getByRole('button', { name: 'Edit user' }).click()
    await page.getByLabel('Display name').fill('Browser verified identity')
    await page.getByRole('button', { name: 'Save user' }).click()
    await expect(enrolled).toContainText('Browser verified identity')
  }

  await page.getByRole('link', { name: 'Roles', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Roles', exact: true })).toBeVisible()
  const roleCode = fixture()
  await page.getByRole('button', { name: 'Add role' }).click()
  await page.getByLabel('Role code').fill(roleCode)
  await page.getByLabel('Role name').fill('Browser operator')
  await page.getByLabel('View enterprise catalog', { exact: true }).check()
  const roleCreated = page.waitForResponse(response => response.request().method() === 'POST'
    && new URL(response.url()).pathname === '/api/v1/iam/roles')
  const rolesReloaded = page.waitForResponse(response => response.request().method() === 'GET'
    && new URL(response.url()).pathname === '/api/v1/iam/roles')
  await page.getByRole('button', { name: 'Save role' }).click()
  expect((await roleCreated).status()).toBe(201)
  expect((await rolesReloaded).status()).toBe(200)
  await expect(page.getByRole('button', { name: 'Save role' })).toBeHidden()
  const browserRole = page.getByRole('row').filter({ hasText: roleCode })
  const rolePages = page.getByRole('navigation', { name: 'Pagination', exact: true })
  await expect(page.getByRole('table')).toBeVisible()
  for (let nextPage = 2; !(await browserRole.count()); nextPage++) {
    const next = rolePages.getByRole('button', { name: 'Next', exact: true })
    await expect(next, 'The created role must appear on a role page').toBeEnabled()
    await next.click()
    await expect(rolePages.getByText(new RegExp('^Page ' + nextPage + ' of '))).toBeVisible()
  }
  await expect(browserRole).toContainText('catalog.read')
  await browserRole.getByRole('button', { name: 'Edit permissions' }).click()
  await page.getByLabel('Role name').fill('Browser auditor')
  await page.getByLabel('Read audit history', { exact: true }).check()
  const updated = page.waitForResponse(response => response.request().method() === 'PUT'
    && /\/api\/v1\/iam\/roles\/[0-9]+$/.test(new URL(response.url()).pathname))
  await page.getByRole('button', { name: 'Save role' }).click()
  const saved = await updated
  expect(saved.status()).toBe(200)
  const correlation = await saved.headerValue('X-Correlation-ID')
  await expect(browserRole).toContainText('audit.read')
  await page.getByRole('link', { name: 'Permissions', exact: true }).click()
  await expect(page.getByText('Manage identities and grants')).toBeVisible()
  await page.getByRole('link', { name: 'Audit history' }).click()
  await expect(page.getByRole('heading', { name: 'Audit history' })).toBeVisible()
  const auditRow = page.getByRole('row').filter({ hasText: correlation })
  await expect(auditRow).toContainText('UPDATE ROLE')
  await auditRow.getByText('View changes').click()
  await expect(auditRow).toContainText('Browser auditor')
  await page.getByRole('button', { name: 'Security events' }).click()
  await expect(page.getByRole('button', { name: 'Security events' })).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page.getByRole('heading', { name: 'Sign in to WarehouseOS' })).toBeVisible()
  await page.goto('/access/users')
  await expect(page.getByRole('button', { name: 'Sign in with Keycloak' })).toBeVisible()
  if (refreshSession) {
    const endpoint = new URL(refreshSession.endpoint)
    expect(endpoint.hostname).toBe('127.0.0.1')
    const loggedOut = await fetch(endpoint, {
      method: 'POST',
      body: new URLSearchParams({ grant_type: 'refresh_token', refresh_token: refreshSession.token,
        client_id: process.env.VITE_WAREHOUSE_OIDC_CLIENT || 'warehouseos-web' }),
    })
    expect(loggedOut.status).toBe(400)
    expect((await loggedOut.json()).error).toBe('invalid_grant')
  }
})

test('scopes the warehouse picker and hides restricted actions for a real viewer', async ({ page, viewerCatalog,
  protectedApi: request }) => {
  test.setTimeout(360_000)
  const subject = process.env.WAREHOUSE_E2E_VIEWER_SUBJECT
  const username = process.env.WAREHOUSE_E2E_VIEWER_USERNAME
  const password = process.env.WAREHOUSE_E2E_VIEWER_PASSWORD
  test.skip(!subject || !username || !password, 'Provide a dedicated Keycloak viewer and its IAM subject.')
  const { records, context } = viewerCatalog
  const key = fixture()
  await test.step('Grant the signed viewer only one warehouse and verify route restrictions', async () => {
    const tenant = await createFixture(request, records, '/api/v1/tenants', key, 'Viewer tenant')
    const company = await createFixture(request, records, '/api/v1/tenants/' + tenant + '/companies', 'CO', 'Company')
    const warehouses = '/api/v1/companies/' + company + '/warehouses'
    const permitted = await createFixture(request, records, warehouses, 'VISIBLE', 'Assigned warehouse')
    const restricted = await createFixture(request, records, warehouses, 'HIDDEN', 'Restricted warehouse')
    const users = await (await request.get('/api/v1/iam/users?size=100')).json()
    if (!users.items.some(user => user.subject === subject)) {
      const created = await request.post('/api/v1/iam/users', { data: { subject, displayName: 'Verification viewer' } })
      expect(created.status()).toBe(201)
    }
    await page.getByRole('link', { name: 'Identity and access' }).click()
    const user = page.getByRole('row').filter({ has: page.getByRole('cell', { name: subject, exact: true }) })
    await user.getByRole('button', { name: 'Manage grants' }).click()
    await page.getByLabel('Search roles by name or code').fill('WAREHOUSE_VIEWER')
    await page.getByRole('button', { name: 'Find roles' }).click()
    const choices = page.getByLabel('Role', { exact: true })
    const viewerRole = choices.getByRole('option', { name: 'Warehouse viewer (WAREHOUSE) · WAREHOUSE_VIEWER', exact: true })
    await expect(viewerRole).toHaveCount(1)
    await choices.selectOption({ label: 'Warehouse viewer (WAREHOUSE) · WAREHOUSE_VIEWER' })
    await page.getByLabel('Warehouse ID').fill(permitted)
    const grant = page.waitForResponse(response => response.request().method() === 'POST'
      && new URL(response.url()).pathname.endsWith('/grants'))
    await page.getByRole('button', { name: 'Grant role' }).click()
    const response = await grant
    expect(response.status()).toBe(201)
    viewerCatalog.grantPath = new URL(response.url()).pathname + '/' + (await response.json()).id

    const viewer = await context.newPage()
    await signIn(viewer, username, password)
    const openAsViewer = path => viewer.evaluate(destination => {
      window.history.pushState(null, '', destination)
      window.dispatchEvent(new PopStateEvent('popstate'))
    }, path)
    const navigation = viewer.getByRole('navigation', { name: 'Application', exact: true })
    await expect(navigation.getByRole('link', { name: 'Identity and access' })).toHaveCount(0)
    await expect(navigation.getByRole('link', { name: 'Audit history' })).toHaveCount(0)
    await expect(navigation.getByRole('link', { name: 'Automation', exact: true })).toHaveCount(0)
    await navigation.getByRole('link', { name: 'Warehouses', exact: true }).click()
    await expect(viewer.getByText('Assigned warehouse')).toBeVisible()
    await expect(viewer.getByText('Restricted warehouse')).toHaveCount(0)
    await viewer.getByRole('link', { name: 'Open zones' }).click()
    await expect(viewer.getByRole('heading', { name: 'Zones', exact: true })).toBeVisible()
    await expect(viewer.getByText('No zones in this scope yet.')).toBeVisible()
    await expect(viewer.getByRole('button', { name: '+ Add zone', exact: true })).toHaveCount(0)
    await viewer.goto('/catalog?scope=' + [tenant, company, restricted].join(','), { waitUntil: 'commit', timeout: 30_000 })
    await expect(viewer.getByRole('alert')).toHaveText('This identity lacks the required permission.')
    await navigation.getByRole('link', { name: 'Master data' }).click()
    await expect(viewer.getByRole('heading', { name: 'Item Master', exact: true })).toBeVisible()
    await expect(viewer.getByLabel('Item view')).toHaveValue(permitted)
    await expect(viewer.getByRole('button', { name: 'Add item', exact: true })).toHaveCount(0)
    await expect(viewer.getByRole('link', { name: 'Suppliers', exact: true })).toHaveCount(0)
    await openAsViewer('/master/items?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('Choose an authorized warehouse.')).toBeVisible()
    await openAsViewer('/inbound/purchase-orders?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Purchase Orders' })).toBeVisible()
    await expect(viewer.getByText('No records in this view.')).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Create purchase order' })).toHaveCount(0)
    await openAsViewer('/inbound/inventory-balances?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/inventory/adjustments?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Inventory Adjustments' })).toBeVisible()
    await expect(viewer.getByText('No records in this view.')).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Request adjustment', exact: true })).toHaveCount(0)
    await openAsViewer('/inventory/details?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/outbound/orders?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Order Management' })).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Create order', exact: true })).toHaveCount(0)
    await openAsViewer('/outbound/planner?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Outbound Planner' })).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Evaluate selected orders', exact: true })).toHaveCount(0)
    await openAsViewer('/outbound/planner?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/outbound/waves/waves?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Wave Details' })).toBeVisible()
    await expect(viewer.getByText('No records in this view.')).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Create empty wave' })).toHaveCount(0)
    await openAsViewer('/outbound/waves/release?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/execution/labels?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Label Management', exact: true })).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Generate carton label' })).toHaveCount(0)
    await openAsViewer('/execution/rf-picking?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/shipping/shipments?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Shipment Planner', exact: true })).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Create shipment', exact: true })).toHaveCount(0)
    await expect(viewer.getByRole('link', { name: 'Shipping Diagnostics' })).toHaveCount(0)
    await openAsViewer('/shipping/dispatch?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
    await openAsViewer('/console/jobs?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Job Definitions' })).toBeVisible()
    await expect(viewer.getByRole('button', { name: 'Create job', exact: true })).toHaveCount(0)
    await openAsViewer('/integrator/inbound?tenant=' + tenant + '&warehouse=' + permitted)
    await expect(viewer.getByRole('heading', { name: 'Inbound Transactions' })).toBeVisible()
    await expect(viewer.getByRole('link', { name: 'Payload Viewer', exact: true })).toHaveCount(0)
    await openAsViewer('/console/jobs?tenant=' + tenant + '&warehouse=' + restricted)
    await expect(viewer.getByText('This view is unavailable in the selected warehouse.')).toBeVisible()
  })
})

test('receives, allocates, picks, packs, ships and dispatches real stock through authenticated workflows', async ({
  page, protectedApi: fixtureApi, mixedWorkload,
}) => {
  const demo = process.env.WAREHOUSE_DEMO_TENANT_CODE
  test.setTimeout(demo && process.env.WAREHOUSE_E2E_URL?.startsWith('https://') ? 720_000 : 360_000)
  async function captureTraining(name) {
    const folder = demo && process.env.WAREHOUSE_E2E_TRAINING_SCREENSHOTS
    if (!folder) return
    try {
      await page.screenshot({ path: `${folder}/${name}.png`, animations: 'disabled', timeout: 5000 })
    } catch {
      console.log('Capture unavailable for ' + name + '.')
    }
  }
  let browserAuthorization
  if (demo) {
    // The browser refreshes its Keycloak token during a long public run. Reuse its current signed scope for fixture calls.
    const apiPrefix = new URL('/api/v1/', process.env.WAREHOUSE_E2E_URL).href
    page.on('request', async sent => {
      if (!sent.url().startsWith(apiPrefix)) return
      const authorization = await sent.headerValue('Authorization').catch(() => null)
      if (authorization?.startsWith('Bearer ')) browserAuthorization = authorization
    })
  }
  function fixtureFetch(path, options) {
    if (browserAuthorization) {
      options = { ...options, headers: { ...options?.headers, Authorization: browserAuthorization } }
    }
    return fixtureApi.fetch(path, options)
  }
  const request = demo ? {
    fetch: fixtureFetch,
    get: (path, options) => fixtureFetch(path, { ...options, method: 'GET' }),
    post: (path, options) => fixtureFetch(path, { ...options, method: 'POST' }),
    put: (path, options) => fixtureFetch(path, { ...options, method: 'PUT' }),
  } : fixtureApi
  const records = []
  const isWorkload = process.env.WAREHOUSE_E2E_MIXED_WORKLOAD === 'true'
  if (isWorkload) {
    expect(demo, 'A benchmark uses its own disposable verification tenant').toBeUndefined()
    expect(process.env.WAREHOUSE_E2E_OPERATIONS, 'The workload requires a scheduler and loopback receiver').toBe('true')
  }
  if (demo) {
    expect(demo).toMatch(/^DEMO_[A-F0-9]{8}$/)
    for (const feature of ['OPERATIONS', 'AUTOMATION', 'SUPPORT', 'RECOVERY', 'PREDICTION']) {
      expect(process.env['WAREHOUSE_E2E_' + feature], 'Demo requires the isolated ' + feature + ' workflow').toBe('true')
    }
  }
  const prefix = demo || 'IN_E2E_' + randomUUID().slice(0, 8).toUpperCase()
  const measure = isWorkload || (process.env.WAREHOUSE_E2E_WRITE_SAMPLES === 'true' && !demo)
  const writeSamples = []
  const observedResponses = []
  const observedActions = [
    ['inventory reserve', /^inventory\/.+\/reservations$/],
    ['inventory release', /^inventory\/.+\/reservations\/\d+\/release$/],
    ['outbound eligibility', /^outbound\/.+\/eligibility$/],
    ['wave allocation preview', /^waves\/.+\/waves\/\d+\/plan$/],
    ['wave release and reservations', /^waves\/.+\/waves\/\d+\/release$/],
    ['task queue claim', /^execution\/.+\/tasks\/\d+\/claim$/],
    ['task execution start', /^execution\/.+\/tasks\/\d+\/start$/],
    ['pick confirmation', /^(execution\/.+\/tasks\/\d+\/pick|automation\/.+\/events\/\d+\/apply-pick)$/],
    ['pack contents', /^execution\/.+\/cartons\/\d+\/pack$/],
    ['seal carton', /^execution\/.+\/cartons\/\d+\/seal$/],
    ['staging assignment', /^execution\/.+\/staging$/],
    ['staging confirmation', /^execution\/.+\/staging\/\d+\/confirm$/],
    ['shipment confirmation', /^shipping\/.+\/shipments\/\d+\/confirm$/],
    ['scheduler enqueue', /^console\/.+\/jobs\/\d+\/run$/],
    ['integration subscription', /^integration\/.+\/subscriptions$/],
  ]
  function observedAction(path, method) {
    if (!measure || method !== 'POST') return undefined
    const endpoint = path.startsWith('/api/v1/') ? path.slice('/api/v1/'.length) : ''
    return observedActions.find(([, pattern]) => pattern.test(endpoint))?.[0]
  }
  if (measure) page.on('response', response => {
    const sent = response.request()
    const name = observedAction(new URL(response.url()).pathname, sent.method())
    if (!name) return
    observedResponses.push(response.finished().then(() => {
      const timing = sent.timing()
      if (timing.requestStart >= 0 && timing.responseEnd >= timing.requestStart) {
        writeSamples.push({ name, status: response.status(),
          milliseconds: Number((timing.responseEnd - timing.requestStart).toFixed(2)) })
      }
    }))
  })
  const tenant = await createFixture(request, records, '/api/v1/tenants', prefix, demo ? 'WarehouseOS synthetic demo ' + prefix : 'Inbound verification tenant')
  const company = await createFixture(request, records, '/api/v1/tenants/' + tenant + '/companies', 'CO', 'Company')
  const warehouse = await createFixture(request, records, '/api/v1/companies/' + company + '/warehouses', 'WH', 'Verification warehouse')
  const workload = isWorkload ? await mixedWorkload(tenant, warehouse) : undefined
  const zone = await createFixture(request, records, '/api/v1/warehouses/' + warehouse + '/zones', 'ZONE', 'Zone')
  const locations = '/api/v1/warehouses/' + warehouse + '/zones/' + zone + '/locations'
  const receiving = await createFixture(request, records, locations, 'RECEIVE', 'Receiving')
  const storage = await createFixture(request, records, locations, 'STORE', 'Storage')
  const second = await createFixture(request, records, locations, 'SECOND', 'Second storage')
  const root = '/api/v1/inbound/tenants/' + tenant + '/warehouses/' + warehouse
  const master = '/api/v1/master/tenants/' + tenant

  async function createMaster(endpoint, attributes) {
    const response = await request.post(master + endpoint, { data: { status: 'ACTIVE', attributes } })
    expect(response.status()).toBe(201)
    return (await response.json()).id
  }
  async function current(collection) {
    const response = await request.get(root + '/' + collection + '?size=1')
    expect(response.status()).toBe(200)
    return (await response.json()).items[0]
  }
  const supplier = await createMaster('/suppliers', { code: 'VENDOR', name: 'Inbound vendor' })
  const item = await createMaster('/items', { code: 'LIVE-SKU', name: 'Live SKU', baseUom: 'EA', lotControlled: false,
    serialControlled: false, expirationRequired: false, hazmat: false, temperatureControlled: false, conveyable: true })
  await createMaster('/items/' + item + '/warehouses/' + warehouse + '/assignments',
    { pickMode: 'EACH', replenishmentEnabled: false })
  const policy = await request.put(root + '/policy', { headers: { 'If-Match': '"0"' }, data: {
    overReceiptPercent: '0', underReceipt: 'EXCEPTION', requireAsn: false, requireInspection: true,
    requireLot: false, requireSerial: false, minExpiryDays: 0, allowItemMix: false, allowLotMix: false,
    putawayOrder: 'PRIORITY', defaultPriority: 1,
  } })
  expect(policy.status()).toBe(200)
  for (const [id, kind, capacity, priority] of [[receiving, 'RECEIVING'], [storage, 'STORAGE', '10', 1], [second, 'STORAGE', '10', 2]]) {
    const profile = await request.put(root + '/location-profiles/' + id, { headers: { 'If-Match': '"0"' },
      data: { kind, capacity, status: 'ACTIVE', hazmatAllowed: false, priority: priority ?? 1 } })
    expect(profile.status()).toBe(200)
  }

  const nav = page.getByRole('navigation', { name: 'Inbound', exact: true })
  const scope = '?tenant=' + tenant + '&warehouse=' + warehouse
  await page.goto('/inbound/purchase-orders' + scope, { waitUntil: 'commit', timeout: 30_000 })
  await expect(page.getByRole('heading', { name: 'Purchase Orders' })).toBeVisible()

  async function edit(label, submit, fill) {
    await page.getByRole('button', { name: label, exact: true }).click()
    const editor = page.getByRole('region', { name: label, exact: true })
    if (fill) await fill(editor)
    await editor.getByRole('button', { name: submit, exact: true }).click()
    await expect(editor).toBeHidden()
  }

  await edit('Create purchase order', 'Save changes', async form => {
    await form.getByLabel('Code', { exact: true }).fill('BROWSER-PO')
    await form.getByLabel('Supplier', { exact: true }).selectOption(supplier)
    await form.getByLabel('Expected delivery date').fill('2027-04-02')
    await form.getByLabel('Item', { exact: true }).selectOption(item)
    await form.getByLabel('Unit of measure').fill('EA')
    await form.getByLabel('Quantity', { exact: true }).fill('1')
  })
  const po = await current('purchase-orders')
  const line = await current('purchase-order-lines')
  await nav.getByRole('link', { name: 'Expected Receipts', exact: true }).click()
  await expect(row(page, 'BROWSER-PO')).toBeVisible()
  await nav.getByRole('link', { name: 'Receiving Workbench', exact: true }).click()
  await edit('Open receipt', 'Save changes', async form => {
    await form.getByLabel('Code', { exact: true }).fill('BROWSER-RECEIPT')
    await form.getByLabel('Purchase order', { exact: true }).selectOption(po.id)
    await form.getByLabel('Receiving location', { exact: true }).selectOption(receiving)
  })
  await edit('RF receive', 'Save scan', async form => {
    await expect(form.getByLabel('Scan SKU or barcode')).toBeFocused()
    await form.getByLabel('Scan SKU or barcode').fill('LIVE-SKU')
    await form.getByLabel('Purchase order line', { exact: true }).selectOption(line.id)
    await form.getByLabel('Unit of measure').fill('EA')
    await form.getByLabel('Quantity', { exact: true }).fill('1')
    await form.getByLabel('LPN code', { exact: true }).fill('RF-LPN-01')
  })
  await expect(page.getByText('Received LPN RF-LPN-01')).toBeVisible()
  await edit('Complete receipt', 'Save changes')
  await nav.getByRole('link', { name: 'Quality Inspection', exact: true }).click()
  await edit('Record inspection result', 'Save changes', form => form.getByLabel('Inspection notes').fill('Count and seal verified'))
  const balance = await current('inventory-balances')
  expect(balance.status).toBe('AVAILABLE')
  expect(balance.allocation_eligible).toBe(false)
  await nav.getByRole('link', { name: 'Putaway Planner', exact: true }).click()
  await edit('Plan putaway', 'Save changes', form => form.getByLabel('Inventory balance', { exact: true }).selectOption(balance.id))
  await nav.getByRole('link', { name: 'Putaway Tasks', exact: true }).click()
  await edit('Start task', 'Save changes')
  await edit('RF putaway', 'Save scan', async form => {
    await expect(form.getByLabel('Scan LPN', { exact: true })).toBeFocused()
    await form.getByLabel('Scan LPN', { exact: true }).fill('RF-LPN-01')
    await form.getByLabel('Scan destination', { exact: true }).fill('STORE')
  })
  await expect(row(page, 'RF-LPN-01')).toContainText('COMPLETED')
  await nav.getByRole('link', { name: 'Inventory Balances', exact: true }).click()
  await expect(row(page, 'RF-LPN-01')).toContainText('STORE')
  expect((await current('inventory-balances')).allocation_eligible).toBe(true)
  await nav.getByRole('link', { name: 'Inventory Transactions', exact: true }).click()
  await page.getByLabel('Status', { exact: true }).selectOption('MOVE')
  await expect(row(page, 'RF-LPN-01')).toContainText('MOVE')
  const audit = await request.get('/api/v1/audit/events?warehouseId=' + warehouse + '&size=100')
  expect(audit.status()).toBe(200)
  const movement = (await audit.json()).items.find(event => event.entityType === 'inventory_balance' && event.action === 'MOVE')
  expect(movement.actorId).toBeTruthy()
  expect(movement.correlationId).toBeTruthy()
  expect(movement.beforeValues.location_id).toBe(receiving)
  expect(movement.afterValues.location_id).toBe(storage)
  await nav.getByRole('link', { name: 'Inbound Planner', exact: true }).click()
  await expect(page.getByText('Findings come from fixed checks on current warehouse records.')).toBeVisible()
  await expect(page.getByText('No records in this view.')).toBeVisible()

  const inventory = page.getByRole('navigation', { name: 'Inventory', exact: true })
  await page.goto('/inventory/summary' + scope)
  await expect(row(page, 'LIVE-SKU')).toContainText('EA')
  await inventory.getByRole('link', { name: 'Inventory Movements', exact: true }).click()
  await edit('Plan movement', 'Save changes', async form => {
    const lpns = await request.get('/api/v1/inventory/tenants/' + tenant + '/warehouses/' + warehouse + '/lpns')
    expect(lpns.ok()).toBeTruthy()
    const [plate] = (await lpns.json()).items
    await form.getByLabel('License plate for a whole move', { exact: true }).selectOption(plate.id)
    await form.getByLabel('Destination', { exact: true }).selectOption(second)
  })
  await edit('Start movement', 'Save changes')
  await edit('RF confirm movement', 'Save scan', async form => {
    const scan = form.getByLabel('Scan license plate', { exact: true })
    await expect(scan).toBeFocused()
    await scan.fill('RF-LPN-01')
    await scan.press('Enter')
    await expect(form.getByLabel('Scan destination', { exact: true })).toBeFocused()
    await form.getByLabel('Scan destination', { exact: true }).fill('SECOND')
  })
  await expect(row(page, 'RF-LPN-01')).toContainText('CONFIRMED')
  await inventory.getByRole('link', { name: 'Cycle Count Planner', exact: true }).click()
  await edit('Schedule cycle count', 'Save changes', async form => {
    await form.getByLabel('Plan code').fill('BROWSER-CYCLE')
    await form.getByLabel('Location', { exact: true }).selectOption(second)
  })
  await edit('Open count', 'Save changes')
  await inventory.getByRole('link', { name: 'Cycle Count Tasks', exact: true }).click()
  await expect(page.getByRole('columnheader', { name: 'Expected quantity' })).toHaveCount(0)
  await edit('Assign to me', 'Save changes')
  await edit('RF submit count', 'Save scan', async form => {
    await expect(form.getByLabel('Scan count location')).toBeFocused()
    await form.getByLabel('Scan count location').fill('SECOND')
    await form.getByLabel('Scan counted license plate').fill('RF-LPN-01')
    await form.getByLabel('Base quantity').fill('1')
  })
  await expect(row(page, 'BROWSER-CYCLE')).toContainText('COUNTED')
  await inventory.getByRole('link', { name: 'Cycle Count Planner', exact: true }).click()
  await edit('Complete count', 'Save changes')
  await expect(row(page, 'BROWSER-CYCLE')).toContainText('COMPLETED')
  await inventory.getByRole('link', { name: 'Transaction History', exact: true }).click()
  const selected = page.getByRole('row').filter({ hasText: 'RF-LPN-01' }).filter({ hasText: 'MOVE' }).first()
  await selected.getByRole('button', { name: 'View record' }).click()
  const detail = page.getByRole('region', { name: 'Record details' })
  await expect(detail.getByText('Stock delta', { exact: true })).toBeVisible()
  await detail.getByRole('link', { name: 'Audit history' }).click()
  await expect(page.getByRole('heading', { name: 'Audit history' })).toBeVisible()
  await expect(page.getByText('MOVE inventory_balance')).toBeVisible()
  await page.goto('/inventory/reconciliations' + scope)
  await page.getByRole('link', { name: 'WarehouseOS Snapshots' }).click()
  await edit('Capture local snapshot', 'Save changes', form => form.getByLabel('Local control reference').fill('BROWSER-WMS'))
  await expect(row(page, 'BROWSER-WMS')).toBeVisible()
  await inventory.getByRole('link', { name: 'Inventory Reconciliation', exact: true }).click()
  await edit('Import external CSV', 'Save changes', async form => {
    const snapshot = form.getByLabel('WarehouseOS snapshot', { exact: true })
    const option = snapshot.locator('option').filter({ hasText: 'BROWSER-WMS' })
    await expect(option).toHaveCount(1)
    await snapshot.selectOption(await option.getAttribute('value'))
    await form.getByLabel('Source system').fill('BROWSER')
    await form.getByLabel('External control reference').fill('BROWSER-EXTERNAL')
    const localTime = new Date()
    localTime.setMinutes(localTime.getMinutes() - localTime.getTimezoneOffset())
    await form.getByLabel('External snapshot time').fill(localTime.toISOString().slice(0, 16))
    await form.getByLabel('CSV content').fill('item,uom,quantity\nLIVE-SKU,EA,2\n')
  })
  await expect(row(page, 'BROWSER-EXTERNAL')).toContainText('REVIEW')
  await row(page, 'BROWSER-EXTERNAL').getByRole('button', { name: 'View record' }).click()
  await page.getByRole('region', { name: 'Record details' }).getByRole('link', { name: 'Reconciliation details' }).click()
  await expect(page.getByRole('heading', { name: 'Reconciliation Findings' })).toBeVisible()
  await expect(row(page, 'QUANTITY_DIFFERENCE')).toBeVisible()

  const address = await createMaster('/addresses', {
    code: 'DEST', name: 'Wave destination', line1: '9 Market Road', city: 'Pune', countryCode: 'IN',
  })
  await createMaster('/customers', { code: 'BUYER', name: 'Wave customer', addressId: address })
  const outbound = '/api/v1/outbound/tenants/' + tenant + '/warehouses/' + warehouse
  const wave = '/api/v1/waves/tenants/' + tenant + '/warehouses/' + warehouse
  async function command(method, path, data, headers) {
    const name = observedAction(path, method)
    const start = name ? performance.now() : 0
    const response = await request.fetch(path, { method, data, headers })
    if (name) writeSamples.push({ name, status: response.status(), milliseconds: Number((performance.now() - start).toFixed(2)) })
    expect(response.ok(), path + ' returned ' + response.status() + ': ' + await response.text()).toBeTruthy()
    return await response.json()
  }
  if (isWorkload) {
    const inventoryApi = '/api/v1/inventory/tenants/' + tenant + '/warehouses/' + warehouse
    const { items: [stock] } = await command('GET', inventoryApi + '/availability?q=LIVE-SKU')
    expect(stock.allocatable_quantity).toBe('1')
    const reference = 'PH19-MIXED-' + randomUUID()
    const demand = await command('POST', inventoryApi + '/demands',
      { itemId: item, quantity: '1', source: 'INTERNAL', reference })
    for (let round = 0; round < 12; round++) {
      const reservation = await command('POST', inventoryApi + '/reservations',
        { demandId: demand.id, balanceId: stock.id, quantity: '1', allowPartial: false,
          expiresAt: new Date(Date.now() + 600_000).toISOString() },
        { 'Idempotency-Key': randomUUID() })
      expect(reservation.reserved_quantity).toBe('1')
      const released = await command('POST', inventoryApi + '/reservations/' + reservation.id + '/release',
        undefined, { 'If-Match': '"' + reservation.version + '"' })
      expect(released.status).toBe('RELEASED')
    }
    const verified = await command('GET', inventoryApi + '/details/' + stock.id)
    expect([verified.quantity, verified.allocatable_quantity, verified.reserved_quantity, verified.held_quantity])
      .toEqual([stock.quantity, stock.allocatable_quantity, stock.reserved_quantity, stock.held_quantity])
    const active = await command('GET', inventoryApi + '/reservations?status=ACTIVE&q=' + encodeURIComponent(reference))
    const released = await command('GET', inventoryApi + '/reservations?status=RELEASED&q=' + encodeURIComponent(reference))
    expect(active.totalElements).toBe(0)
    expect(released.totalElements).toBe(12)
  }
  const day = new Date().toISOString().slice(0, 10)
  const order = await command('POST', outbound + '/orders', {
    code: 'BROWSER-WAVE-DEMAND', header: { type: 'CUSTOMER', priority: 'HIGH', serviceLevel: 'STANDARD',
      customer: 'BUYER', destination: 'DEST', eventCode: 'BROWSER', requestedShipDate: day,
      lateShipDate: new Date(Date.now() + 86_400_000).toISOString().slice(0, 10) },
    lines: [{ lineReference: '1', item: 'LIVE-SKU', uom: 'EA', quantity: '1' }],
  }, { 'Idempotency-Key': randomUUID() })
  // A body is optional for this state transition.
  await command('POST', outbound + '/orders/' + order.id + '/validate', undefined, { 'If-Match': '"0"' })
  await command('POST', outbound + '/eligibility', { orderIds: [Number(order.id)] })
  const strategy = await command('PUT', wave + '/strategies', {
    code: 'BROWSER-FEFO', ordering: 'FEFO', packaging: 'EACH', preferPickFace: false, consolidate: false,
  }, { 'If-Match': '"0"' })
  const releasePolicy = await command('PUT', wave + '/policies', {
    code: 'BROWSER-STRICT', allowPartial: false, shortageAction: 'BLOCK', requirePickFace: false,
    reservationMinutes: 30, allowReleasedCancel: true,
  }, { 'If-Match': '"0"' })

  await page.goto('/outbound/waves/planner' + scope)
  await expect(page.locator('[data-navigation-id="OUTBOUND_WAVE_PLANNER"]')).toBeVisible()
  await page.getByLabel('Order priority').fill('HIGH')
  await page.getByLabel('Event code').fill('BROWSER')
  await page.getByRole('button', { name: 'Apply filters' }).click()
  await expect(page).toHaveURL(/priority=HIGH/)
  await page.getByRole('checkbox', { name: 'Select order BROWSER-WAVE-DEMAND' }).check()
  await expect(page.getByRole('region', { name: 'Selected wave demand' })).toContainText('1 EA')
  await page.getByRole('button', { name: 'Create wave from selection' }).click()
  const create = page.getByRole('region', { name: 'Create wave', exact: true })
  await create.getByLabel('Wave code').fill('BROWSER-WAVE')
  await create.getByLabel('Allocation strategy').selectOption(strategy.id)
  await create.getByLabel('Release policy').selectOption(releasePolicy.id)
  await create.getByRole('button', { name: 'Save wave' }).click()
  await expect(page.getByRole('heading', { name: 'Wave Details', exact: true })).toBeVisible()
  const waveId = new URL(page.url()).searchParams.get('record')
  expect(waveId).toBeTruthy()
  await edit('Plan or replan wave', 'Save changes')
  await expect(row(page, 'BROWSER-WAVE')).toContainText('PLANNED')
  await page.goto('/outbound/waves/candidates' + scope + '&waveId=' + waveId)
  const candidate = row(page, 'RF-LPN-01')
  await expect(candidate).toContainText('SECOND')
  await expect(candidate).toContainText('SELECTED')
  await page.goto('/outbound/waves/release' + scope + '&waveId=' + waveId)
  await edit('Confirm wave release', 'Save changes', async editor => {
    await expect(editor.getByLabel('Selected plan version')).toHaveValue('1')
    await editor.getByLabel('I authorize reservations and pick task creation').check()
  })
  await expect(row(page, 'BROWSER-WAVE')).toContainText('RELEASED')
  await page.goto('/outbound/waves/tasks' + scope + '&waveId=' + waveId)
  await expect(row(page, 'RF-LPN-01')).toContainText('READY')
  const allocation = await command('GET', wave + '/allocations?waveId=' + waveId)
  expect(allocation.items).toHaveLength(1)
  expect(allocation.items[0].reservation_id).toBeTruthy()
  expect((await current('inventory-balances')).quantity).toBe('1')
  await page.goto('/outbound/waves/release' + scope + '&waveId=' + waveId)
  await edit('Cancel wave', 'Save changes', editor => editor.getByLabel('Notes').fill('Unstarted browser verification pick'))
  await expect(row(page, 'BROWSER-WAVE')).toContainText('CANCELLED')

  const { items: [openLine] } = await command('GET', wave + '/order-lines?parent=' + order.id)
  const lineWave = await command('POST', wave + '/waves', {
    code: 'BROWSER-LINE-WAVE', strategyId: strategy.id, policyId: releasePolicy.id,
    selection: { lines: [{ lineId: openLine.id, quantity: '0.5' }] },
  }, { 'Idempotency-Key': randomUUID() })
  await page.goto('/outbound/waves/demand' + scope + '&waveId=' + lineWave.id)
  await expect(row(page, 'BROWSER-WAVE-DEMAND')).toContainText('0.5')
  await edit('Remove line demand', 'Save changes')
  await expect(page.getByText('No records in this view.')).toBeVisible()

  const execution = '/api/v1/execution/tenants/' + tenant + '/warehouses/' + warehouse
  const executionWave = await command('POST', wave + '/waves', {
    code: 'BROWSER-EXECUTION', strategyId: strategy.id, policyId: releasePolicy.id, selection: { orderIds: [order.id] },
  }, { 'Idempotency-Key': randomUUID() })
  let plan = await command('POST', wave + '/waves/' + executionWave.id + '/plan', undefined, { 'If-Match': '"0"' })
  if (process.env.WAREHOUSE_E2E_RECOVERY === 'true') {
    const support = '/api/v1/support/tenants/' + tenant + '/warehouses/' + warehouse
    const incident = await command('POST', support + '/incidents', {
      category: 'WAVE', severity: 'MEDIUM', title: 'Review a fresh wave plan',
      description: 'Synthetic planning review', origin: 'MANUAL', affectedType: 'WAVE', affectedId: executionWave.id,
    })
    const incidentPath = support + '/incidents/' + incident.id
    async function investigate(revision) {
      let current = await command('POST', incidentPath + '/investigations', undefined, { 'If-Match': '"' + revision + '"' })
      const investigationPath = incidentPath + '/investigations/' + current.id
      for (let step = 0; step < 8 && current.status === 'READY'; step++) {
        current = await command('POST', investigationPath + '/advance', { sequence: current.active_step, useModel: false })
      }
      return current
    }
    let investigation = await investigate(incident.version)
    const timeout = investigation.steps?.find(step => ['ENGINE_TIMEOUT', 'STATEMENT_TIMEOUT'].includes(step.outcome_code))
    if (investigation.status === 'PARTIAL' && timeout) {
      console.info('Retrying the read-only investigation after ' + timeout.outcome_code)
      investigation = await investigate((await command('GET', incidentPath)).version)
    }
    expect(investigation.status, JSON.stringify(investigation.steps?.map(step => [step.code, step.outcome_code]))).toBe('COMPLETE')
    await page.goto('/support/recovery' + scope + '&incident=' + incident.id + '&run=' + investigation.id)
    await expect(page.getByRole('heading', { name: 'Recovery Control Center' })).toBeVisible()
    await page.getByText(/^Replan wave · Target #/).click()
    await page.getByLabel('Plan reason').fill('Review approved browser replan')
    await page.getByRole('button', { name: 'Save recovery draft' }).click()
    await expect(page.getByRole('heading', { name: /^Request #/ })).toBeVisible()
    const recoveryRecord = new URL(page.url()).searchParams.get('record')
    await expect(page.getByRole('button', { name: 'Execute approved step' })).toHaveCount(0)
    await page.getByLabel('Decision or revision reason').fill('Submit the exact wave revision')
    await page.getByRole('button', { name: 'Submit for approval' }).click()
    const recoveryEndpoint = '/api/v1/recovery/tenants/' + tenant + '/warehouses/' + warehouse
    await expect.poll(async () => {
      const detail = await command('GET', recoveryEndpoint + '/requests/' + recoveryRecord)
      return detail.request.status
    }).toBe('SUBMITTED')
    await page.getByRole('link', { name: 'Pending approvals' }).click()
    await page.getByRole('link', { name: new RegExp('^Request #' + recoveryRecord + '\\b') }).click()
    await page.getByLabel('Decision or revision reason').fill('Review current unreleased demand')
    await page.getByRole('button', { name: 'Approve revision' }).click()
    const execute = page.getByRole('button', { name: 'Execute approved step' })
    await expect(execute).toBeDisabled()
    const recoveryApi = '/api/v1/recovery/tenants/' + tenant + '/warehouses/' + warehouse + '/requests/' + recoveryRecord
    const altered = await request.post(recoveryApi + '/execute', {
      data: { revision: 1, sequence: 1, confirmed: true, targetId: Number(executionWave.id) + 1 },
    })
    expect(altered.status()).toBe(400)
    await page.getByLabel('Confirm revision 1, step 1').check()
    await execute.click()
    await expect(page.getByText('Step 1 receipt and after evidence')).toBeVisible()
    await page.getByRole('button', { name: 'Record verification' }).click()
    await expect(page.getByText('Step 1 verification · Insufficient evidence')).toBeVisible()
    expect((await command('GET', incidentPath)).status).toBe('INVESTIGATING')
    const newVersion = await command('GET', wave + '/waves/' + executionWave.id)
    plan = { ...newVersion, plan_version: String(Number(plan.plan_version) + 1) }
  }
  await command('POST', wave + '/waves/' + executionWave.id + '/release', { planVersion: plan.plan_version, confirmed: true },
    { 'If-Match': '"' + plan.version + '"', 'Idempotency-Key': randomUUID() })
  const { items: [picking] } = await command('GET', execution + '/tasks?parent=' + executionWave.id)
  async function executionLocation(code, kind, extra = {}) {
    const location = await createFixture(request, records, locations, code, code)
    await command('PUT', execution + '/locations/' + location, { kind, capacity: '5', hazmatAllowed: false, active: true, ...extra },
      { 'If-Match': '"0"' })
    return location
  }
  const buffer = await executionLocation('TOTE-BUFFER', 'PICK_BUFFER')
  const station = await executionLocation('PACK-01', 'PACK_STATION')
  const stage = await executionLocation('OUT-STAGE', 'STAGING', { destinationCode: 'DEST' })
  await createMaster('/items/' + item + '/dimensions',
    { kind: 'EACH', lengthMm: '10', widthMm: '10', heightMm: '10', weightG: '10' })
  const cartonType = await command('PUT', execution + '/carton-types', {
    code: 'BROWSER-BOX', lengthMm: '20', widthMm: '20', heightMm: '20', tareG: '10',
    maxGrossG: '100', maxUtilization: '0.8', hazmatAllowed: false, active: true,
  }, { 'If-Match': '"0"' })
  await command('POST', execution + '/pick-containers', { code: 'BROWSER-TOTE', orderId: order.id, locationId: buffer },
    { 'Idempotency-Key': randomUUID() })

  await page.goto('/execution/rf-picking' + scope, { waitUntil: 'commit', timeout: 30_000 })
  await expect(page.locator('[data-navigation-id="EXECUTION_RF_PICKING"]')).toBeVisible({ timeout: 25_000 })
  await edit('Claim pick', 'Save changes')
  await edit('Start pick', 'Save changes')
  if (process.env.WAREHOUSE_E2E_AUTOMATION === 'true') {
    const automation = '/api/v1/automation/tenants/' + tenant + '/warehouses/' + warehouse
    await page.goto('/automation/controllers' + scope)
    await expect(page.getByRole('heading', {name:'Automation Console'})).toBeVisible()
    await expect(page.getByRole('combobox', {name:'Automation warehouse'})).toHaveValue(warehouse)
    const automationStatus = page.locator('main[data-navigation-id="AUTOMATION_CONSOLE"]').getByRole('status')
    await page.getByLabel('Controller code', {exact:true}).fill('BROWSER-PTL')
    await page.getByLabel('Heartbeat seconds', {exact:true}).fill('60')
    await page.getByLabel('Acknowledgement seconds', {exact:true}).fill('120')
    await page.getByRole('button', {name:'Save controller'}).click()
    await expect(row(page, 'BROWSER-PTL')).toContainText('DISCONNECTED')
    const [controller] = await command('GET', automation + '/controllers')
    const ptlStation = await command('POST', automation + '/stations',
      {controllerId:controller.id, code:'BROWSER-STATION', zoneId:zone, locationId:second})
    const address = await command('POST', automation + '/addresses', {stationId:ptlStation.id, address:'LIGHT-01'})
    await page.getByRole('link', {name:'PTL operator'}).click()
    await page.getByLabel('Started pick task ID').fill(picking.id)
    await page.getByLabel('Light address ID').fill(address.id)
    await page.getByLabel('Current task revision').fill('2')
    await page.getByRole('button', {name:'Activate picking light'}).click()
    await expect(page.getByRole('heading', {name:/^Assignment #/})).toBeVisible()
    await page.getByRole('link', {name:'Simulator', exact:true}).click()
    await page.getByLabel('Controller ID', {exact:true}).fill(controller.id)
    await page.getByRole('button', {name:'Connect simulator'}).click()
    await page.getByRole('button', {name:'Heartbeat', exact:true}).click()
    await page.getByRole('button', {name:'Poll for command'}).click()
    await expect(page.getByText('Light LIGHT-01 · display quantity 1')).toBeVisible()
    await page.getByRole('button', {name:'Acknowledge command'}).click()
    await expect(automationStatus).toContainText('Device acknowledgement recorded.')
    await page.getByLabel('Confirmed quantity').fill('1')
    await page.getByRole('button', {name:'Send pick evidence'}).click()
    await expect(automationStatus).toContainText('Send pick evidence completed.')
    await page.getByRole('button', {name:'Repeat last event'}).click()
    await expect(automationStatus).toContainText('Event replay received.')
    await page.getByRole('link', {name:'Review PTL assignment'}).click()
    await page.getByLabel('Source location scan').fill('SECOND')
    await page.getByLabel('Source LPN scan').fill('RF-LPN-01')
    await page.getByLabel('Item scan').fill('LIVE-SKU')
    await page.getByLabel('Tote scan').fill('BROWSER-TOTE')
    await page.getByRole('button', {name:'Apply verified pick'}).click()
    await expect(page.getByText('BUSINESS_CONFIRMED', {exact:true})).toBeVisible()
    await page.goto('/execution/rf-picking' + scope)
  } else {
    await edit('RF confirm pick', 'Save scan', async form => {
      const location = form.getByLabel('Scan source location')
      await expect(location).toBeFocused()
      await location.fill('SECOND')
      await location.press('Enter')
      await expect(form.getByLabel('Scan source LPN')).toBeFocused()
      await form.getByLabel('Scan source LPN').fill('RF-LPN-01')
      await form.getByLabel('Scan SKU or barcode').fill('LIVE-SKU')
      await form.getByLabel('Scan destination tote').fill('BROWSER-TOTE')
      await form.getByLabel('Base quantity').fill('1')
    })
  }
  await expect(row(page, picking.id)).toContainText('COMPLETED')
  const { items: [confirmedPick] } = await command('GET', execution + '/pick-confirmations?parent=' + picking.id)

  await page.goto('/execution/packing-sessions' + scope)
  await edit('Start packing session', 'Save changes', async form => {
    await form.getByLabel('Packing station', { exact: true }).selectOption(station)
    await form.getByLabel('Order', { exact: true }).selectOption(order.id)
  })
  const { items: [packing] } = await command('GET', execution + '/packing-sessions?status=OPEN')
  await page.goto('/execution/cartons' + scope)
  await edit('Create carton', 'Save changes', async form => {
    await form.getByLabel('Carton identifier').fill('BROWSER-CARTON')
    await form.getByLabel('Packing session', { exact: true }).selectOption(packing.id)
    await form.getByLabel('Carton type', { exact: true }).selectOption(cartonType.id)
  })
  await edit('RF pack item', 'Save scan', async form => {
    await form.getByLabel('Scan picked tote').fill('BROWSER-TOTE')
    await form.getByLabel('Scan SKU or barcode').fill('LIVE-SKU')
    await form.getByLabel('Pick confirmation', { exact: true }).selectOption(confirmedPick.id)
    await form.getByLabel('Base quantity').fill('1')
  })
  await edit('Close and seal carton', 'Save scan', async form => {
    await form.getByLabel('Scan seal').fill('BROWSER-SEAL')
    await form.getByLabel('Measured gross weight (g)').fill('22')
    for (const dimension of ['length', 'width', 'height']) await form.getByLabel('External ' + dimension + ' (mm)').fill('22')
  })
  const { items: [carton] } = await command('GET', execution + '/cartons?status=SEALED')
  expect((await command('GET', execution + '/diagnostics?status=MISSING_LABEL')).items).toHaveLength(1)
  await page.goto('/execution/labels' + scope)
  await edit('Generate carton label', 'Save changes', form => form.getByLabel('Carton', { exact: true }).selectOption(carton.id))
  await expect(page.getByRole('region', { name: 'Printable internal label' }).getByRole('img')).toBeVisible()
  await page.goto('/execution/cartons' + scope)
  await edit('Assign staging', 'Save changes', form => form.getByLabel('Staging location', { exact: true }).selectOption(stage))
  await page.goto('/execution/staging' + scope)
  await edit('RF confirm staging', 'Save scan', async form => {
    await form.getByLabel('Scan carton').fill('C-' + carton.id)
    await form.getByLabel('Scan staging location').fill('OUT-STAGE')
  })
  await expect(row(page, 'BROWSER-CARTON')).toContainText('CONFIRMED')
  await page.goto('/execution/wave-progress' + scope)
  await expect(row(page, 'BROWSER-EXECUTION')).toContainText('READY_FOR_SHIPMENT')
  const progress = await command('GET', execution + '/wave-progress/' + executionWave.id)
  expect([progress.allocated_quantity, progress.picked_quantity, progress.packed_quantity, progress.staged_quantity]).toEqual(['1', '1', '1', '1'])
  const stocks = await command('GET', root + '/inventory-balances')
  expect(stocks.items.reduce((sum, stock) => sum + Number(stock.quantity), 0)).toBe(1)

  const shipping = '/api/v1/shipping/tenants/' + tenant + '/warehouses/' + warehouse
  const carrier = await createMaster('/carriers', { code: 'LOCAL-CARRIER', name: 'Local carrier' })
  const gateLocation = await createFixture(request, records, locations, 'SHIP-GATE', 'Shipping gate')
  const dock = await createFixture(request, records, locations, 'SHIP-DOCK', 'Shipping dock')
  const initialMatch = { 'If-Match': '"0"' }
  await command('PUT', root + '/location-profiles/' + dock, {
    kind: 'DOCK', priority: 1, status: 'ACTIVE', hazmatAllowed: false,
  }, initialMatch)
  const gate = await command('PUT', shipping + '/gates/' + gateLocation, { active: true }, initialMatch)
  await page.goto('/shipping/gates' + scope)
  await edit('Edit gate', 'Save changes', async form => await expect(form.getByLabel('Active', { exact: true })).toBeChecked())
  expect((await command('GET', shipping + '/gates/' + gate.id)).version).toBe('1')
  const trailer = await command('POST', shipping + '/trailers', {
    code: 'BROWSER-TRAILER', carrierId: carrier, equipment: 'DRY', maxWeightG: 100_000,
    maxVolumeMm3: 1_000_000_000, lengthMm: 1000, widthMm: 1000, heightMm: 1000,
    hazmatAllowed: false, palletAllowed: true,
  })
  const visit = await command('POST', shipping + '/visits', { trailerId: trailer.id, gateId: gate.id },
    { 'Idempotency-Key': randomUUID() })
  const now = Date.now()
  const startsAt = new Date(now).toISOString()
  const endsAt = new Date(now + 30 * 60_000).toISOString()
  const slot = await command('POST', shipping + '/appointments', {
    visitId: visit.id, dockLocationId: dock, startsAt, endsAt,
  })
  await command('POST', shipping + '/appointments/' + slot.id + '/activate', undefined, initialMatch)
  await command('PUT', shipping + '/policies', { allowPartial: false, requireSeal: true, requireManifest: true }, initialMatch)

  await page.goto('/shipping/shipments' + scope)
  await expect(page.locator('[data-navigation-id="OUTBOUND_SHIPMENT_PLANNER"]')).toBeVisible()
  await edit('Create shipment', 'Save changes', async form => {
    await form.getByLabel('Shipment code').fill('BROWSER-SHIP')
    await form.getByLabel('Carrier', { exact: true }).selectOption(carrier)
    const localMinute = await page.evaluate(([start, end]) => [start, end].map(value => {
      const time = new Date(value)
      time.setMinutes(time.getMinutes() - time.getTimezoneOffset())
      return time.toISOString().slice(0, 16)
    }), [startsAt, endsAt])
    await form.getByLabel('Window start (local time)').fill(localMinute[0])
    await form.getByLabel('Window end (local time)').fill(localMinute[1])
    await form.getByLabel('Staged carton', { exact: true }).selectOption(carton.id)
  })
  const { items: [shipment] } = await command('GET', shipping + '/shipments?q=BROWSER-SHIP')
  await captureTraining('shipment-planned')
  if (process.env.WAREHOUSE_E2E_COPILOT === 'true') {
    const providerModel = process.env.WAREHOUSE_E2E_COPILOT_GEMINI_MODEL
    if (providerModel) {
      const assistant = '/api/v1/copilot/tenants/' + tenant + '/warehouses/' + warehouse
      await command('PUT', assistant + '/model', { provider: 'GEMINI', allowExternalClassification: true }, initialMatch)
    }
    await page.getByRole('button', { name: 'AI Copilot', exact: true }).click()
    const copilot = page.getByLabel('AI Copilot', { exact: true })
    if (providerModel) await copilot.getByRole('checkbox', { name: 'Check intent labels with Gemini' }).check()
    await copilot.getByLabel('Ask the Copilot').fill('cancel shipment #' + shipment.id)
    await copilot.getByRole('button', { name: 'Send question' }).click()
    await expect(copilot.getByLabel('Review-only action proposal')).toContainText('Cancel shipment #' + shipment.id,
      { timeout: providerModel ? 18_000 : 10_000 })
    await expect(copilot.getByText('No business command was sent.', { exact: false })).toBeVisible()
    if (providerModel) {
      await expect(copilot.getByText('Gemini verified the fixed routing labels.', { exact: false })).toBeVisible()
      await expect(copilot.getByText(providerModel, { exact: false })).toBeVisible()
    }
    expect((await command('GET', shipping + '/shipments/' + shipment.id)).status).toBe('PLANNED')
    await copilot.getByRole('button', { name: 'Close Copilot' }).click()
  }
  await page.goto('/shipping/loads' + scope)
  await edit('Create manual load', 'Save changes', async form => {
    await form.getByLabel('Load code').fill('BROWSER-LOAD')
    await form.getByLabel('Active outbound dock appointment', { exact: true }).selectOption(slot.id)
    await form.getByLabel('Shipment', { exact: true }).selectOption(shipment.id)
  })
  const { items: [load] } = await command('GET', shipping + '/loads?q=BROWSER-LOAD')
  await page.goto('/shipping/rf-loading' + scope)
  await edit('RF load carton', 'Save scan', async form => {
    const trailerScan = form.getByLabel('Scan trailer')
    const dockScan = form.getByLabel('Scan dock')
    await expect(trailerScan).toBeFocused()
    await trailerScan.fill('BROWSER-TRAILER')
    await trailerScan.press('Enter')
    await expect(dockScan).toBeFocused()
    await dockScan.fill('SHIP-DOCK')
    await form.getByLabel('Scan carton or pallet').fill('C-' + carton.id)
  })
  const loaded = await command('GET', shipping + '/loads/' + load.id)
  expect(loaded.loaded_quantity).toBe('1')
  expect((await command('GET', root + '/inventory-balances')).items.reduce((sum, stock) => sum + Number(stock.quantity), 0)).toBe(1)
  await page.goto('/shipping/load-verification' + scope)
  await edit('Verify load', 'Save changes')
  await expect(row(page, 'BROWSER-LOAD')).toContainText('Yes')
  await page.goto('/shipping/trailer-closure' + scope)
  await edit('Close trailer', 'Save scan', form => form.getByLabel('Seal number').fill('BROWSER-GATE-SEAL'))
  await expect(row(page, 'BROWSER-LOAD')).toContainText('CLOSED')
  await page.goto('/shipping/shipment-confirmation' + scope)
  await edit('Confirm shipment', 'Save changes', form => form.getByLabel('Confirm that physical stock should be deducted').check())
  expect((await command('GET', shipping + '/order-progress/' + order.id)).status).toBe('SHIPPED')
  expect((await command('GET', root + '/inventory-balances')).items.reduce((sum, stock) => sum + Number(stock.quantity), 0)).toBe(0)
  await page.goto('/shipping/documents' + scope)
  await edit('Generate internal document', 'Save changes', form => form.getByLabel('Load', { exact: true }).selectOption(load.id))
  await row(page, 'LOAD_MANIFEST').getByRole('button', { name: 'View record' }).click()
  await expect(page.getByRole('region', { name: 'Internal document' })).toContainText('BROWSER-GATE-SEAL')
  await expect(page.getByRole('link', { name: 'Download text' })).toBeVisible()
  await page.goto('/shipping/dispatch' + scope)
  await edit('Dispatch trailer', 'Save scan', async form => {
    await form.getByLabel('Departure gate', { exact: true }).selectOption(gate.id)
    await form.getByLabel('Seal number').fill('BROWSER-GATE-SEAL')
  })
  await expect(row(page, 'BROWSER-LOAD')).toContainText('DISPATCHED')
  expect((await command('GET', execution + '/wave-progress/' + executionWave.id)).status).toBe('COMPLETED')
  expect((await command('GET', root + '/inventory-balances')).items.reduce((sum, stock) => sum + Number(stock.quantity), 0)).toBe(0)
  await page.goto('/shipping/diagnostics' + scope + '&status=CONFIRMED_WITHOUT_DISPATCH')
  await expect(page.getByText('No records in this view.')).toBeVisible()

  if (process.env.WAREHOUSE_E2E_COPILOT === 'true') {
    await page.goto('/shipping/shipment-details' + scope + '&record=' + shipment.id)
    await page.getByRole('button', { name: 'AI Copilot', exact: true }).click()
    const copilot = page.getByLabel('AI Copilot', { exact: true })
    await expect(copilot.getByRole('combobox', { name: 'Copilot warehouse', exact: true })).toHaveValue(warehouse)
    await expect(copilot.getByText('Context Outbound shipment details · #' + shipment.id)).toBeVisible()
    await copilot.getByRole('button', { name: 'Analyze this view' }).click()
    await expect(copilot.getByText('No matching evidence was returned', { exact: false })).toBeVisible()
    const ask = async text => {
      await copilot.getByLabel('Ask the Copilot').fill(text)
      await copilot.getByRole('button', { name: 'Send question' }).click()
    }
    await ask('show shipment #' + shipment.id)
    await expect(copilot.getByText('BROWSER-SHIP', { exact: true })).toBeVisible()
    await ask('cancel shipment #' + shipment.id)
    await expect(copilot.getByText('an authorized proposal could not be formed', { exact: false })).toBeVisible()
    await expect(copilot.getByLabel('Review-only action proposal')).toHaveCount(0)
    expect((await command('GET', shipping + '/shipments/' + shipment.id)).status).toBe('CONFIRMED')
    await copilot.getByRole('button', { name: 'Helpful', exact: true }).last().click()
    await expect(copilot.getByText('Feedback saved')).toBeVisible()
    await ask('Open wave planning')
    await copilot.locator('[data-navigation-id="OUTBOUND_WAVE_PLANNER"]').click()
    await expect(page).toHaveURL(/\/outbound\/waves\/planner\?/)
    await expect(copilot.getByText('BROWSER-SHIP', { exact: true }).first()).toBeVisible()
    await captureTraining('copilot')
    await copilot.getByRole('button', { name: 'Delete conversation' }).click()
    await copilot.getByRole('button', { name: 'Confirm deletion' }).click()
    await expect(copilot.getByRole('combobox', { name: 'Conversation', exact: true })).toHaveValue('')
    await copilot.getByRole('button', { name: 'Close Copilot' }).press('Escape')
    await expect(copilot).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'AI Copilot', exact: true })).toBeFocused()

    await page.goto('/copilot/knowledge' + scope)
    await page.getByLabel('Document code').fill('BROWSER_SOP')
    await page.getByLabel('Document title').fill('Dispatch verification SOP')
    await page.getByLabel('Source reference').fill('E2E-SOP-V1')
    await page.getByLabel('Approved document text').fill('After dispatch, confirm the browser seal control log.')
    await page.getByRole('button', { name: 'Publish document' }).click()
    await expect(page.getByText('Document published.')).toBeVisible()
    await page.getByLabel('Search approved knowledge').fill('seal control')
    await page.getByRole('button', { name: 'Search knowledge' }).click()
    await expect(page.getByText('E2E-SOP-V1 · Revision 1 · Section 1')).toBeVisible()
  }

  if (process.env.WAREHOUSE_E2E_WORKBENCH === 'true') {
    await page.goto('/copilot/sql' + scope)
    await expect(page.getByRole('heading', { name: 'AI SQL Workbench' })).toBeVisible()
    const sqlEditor = page.getByLabel('PostgreSQL query')
    await sqlEditor.fill('SELECT code, status FROM diagnostics.shipment_progress ORDER BY id LIMIT 10')
    await page.getByRole('button', { name: 'Validate SQL', exact: true }).click()
    await expect(page.getByLabel('Validated query')).toContainText('diagnostics.shipment_progress')
    await page.getByRole('button', { name: 'Execute read-only query' }).click()
    const results = page.getByLabel('Query results')
    await expect(results.getByRole('row').filter({ hasText: 'BROWSER-SHIP' })).toContainText('CONFIRMED')
    await captureTraining('workbench-result')
    await page.getByLabel('Saved query name').fill('Shipped sample')
    await page.getByRole('button', { name: 'Save validated SQL' }).click()
    await expect(page.getByRole('button', { name: 'Shipped sample' })).toBeVisible()
    const download = page.waitForEvent('download')
    await page.getByRole('button', { name: 'Execute and export CSV' }).click()
    expect((await download).suggestedFilename()).toBe('warehouse-diagnostic.csv')
    await sqlEditor.fill('SELECT code FROM diagnostics.shipment_progress FOR UPDATE')
    await expect(page.getByRole('button', { name: 'Execute read-only query' })).toHaveCount(0)
    await page.getByRole('button', { name: 'Validate SQL', exact: true }).click()
    await expect(page.getByRole('alert')).toContainText('bounded SELECT')
    await page.getByRole('link', { name: 'Database Explorer', exact: true }).click()
    await expect(page.getByRole('heading', { name: 'Database Explorer' })).toBeVisible()
    await page.getByRole('combobox', { name: 'Diagnostic schema' }).selectOption('shipment_progress')
    await expect(page.getByText('Both records must belong to the same tenant and warehouse.')).toBeVisible()
  }

  if (process.env.WAREHOUSE_E2E_SUPPORT === 'true') {
    await page.goto('/support/new' + scope)
    await expect(page.getByRole('heading', {name:'AI Support Engineer'})).toBeVisible()
    await page.getByLabel('Incident title').fill('Review shipment evidence')
    await page.getByLabel('Reported symptoms').fill('Synthetic report after confirmed dispatch')
    await page.getByLabel('Incident category').selectOption('SHIPPING')
    await page.getByLabel('Affected record type').selectOption('SHIPMENT')
    await page.getByLabel('Affected record ID').fill(shipment.id)
    await page.getByRole('button', {name:'Submit incident'}).click()
    await expect(page.getByRole('heading', {name:'Review shipment evidence'})).toBeVisible()
    await page.getByLabel('Engineer comment').fill('Confirm the posted event and shipment state')
    await page.getByRole('button', {name:'Add comment'}).click()
    await expect(page.getByText('Confirm the posted event and shipment state')).toBeVisible()
    await page.getByRole('button', {name:'Plan investigation'}).click()
    for (let step=0; step<5; step++) await page.getByRole('button', {name:'Run next check'}).click()
    await expect(page.getByRole('heading', {name:'Review-only resolution plan'})).toBeVisible()
    await expect(page.getByLabel('Investigation evidence')).toContainText(/Deterministic|Unknown/)
    await captureTraining('support-evidence')
    await expect(page.getByRole('button', {name:'Close after verification'})).toHaveCount(0)
    expect((await command('GET', shipping + '/shipments/' + shipment.id)).status).toBe('CONFIRMED')
    await page.getByRole('link', {name:'Known errors and runbooks'}).click()
    await expect(page.getByRole('heading', {name:'Known errors and runbooks'})).toBeVisible()
  }

  if (process.env.WAREHOUSE_E2E_PREDICTION === 'true') {
    await page.goto('/intelligence/datasets'+scope)
    await expect(page.getByRole('heading',{name:'AI Intelligence'})).toBeVisible()
    await page.getByLabel('First business date').fill('2025-07-01')
    await page.getByLabel('Last business date').fill('2025-10-28')
    await page.getByRole('button',{name:'Capture dataset'}).click()
    await expect(page.getByText('Dataset captured',{exact:true})).toBeVisible()
    await expect(page.getByText('Synthetic demonstration data',{exact:true})).toBeVisible()
    await page.getByRole('button',{name:'Evaluate demand forecast'}).click()
    await page.getByRole('link',{name:/^Inspect forecast #/}).click()
    await expect(page.getByRole('heading',{name:/^Prediction #/})).toBeVisible()
    await expect(page.getByText('Synthetic demonstration data',{exact:true})).toBeVisible()
    await expect(page.getByRole('cell',{name:'2025-10-29'})).toBeVisible()
    await captureTraining('intelligence-forecast')
    await page.getByRole('button',{name:'Record feedback'}).click()
    await expect(page.getByText('Feedback recorded',{exact:true})).toBeVisible()
    await page.getByRole('button',{name:'Open support incident'}).click()
    await expect(page.getByRole('link',{name:/^Incident #/})).toBeVisible()
    await page.getByRole('link',{name:/^Incident #/}).click()
    await expect(page.getByRole('heading',{name:/^Synthetic intelligence review/})).toBeVisible()
  }

  if (process.env.WAREHOUSE_E2E_OPERATIONS === 'true') {
    const integration = '/api/v1/integration/tenants/' + tenant + '/warehouses/' + warehouse
    const scheduler = '/api/v1/console/tenants/' + tenant + '/warehouses/' + warehouse
    const external = await command('POST', integration + '/systems', { code: 'SIMULATED-TMS', name: 'Controlled receiver' })
    const receiver = await command('POST', integration + '/endpoints',
      { systemId: external.id, code: 'TEST-HTTP', destinationRef: 'EDGE_RECEIVER' })
    const definition = await command('PUT', integration + '/interfaces', {
      systemId: external.id, code: 'SHIPMENT-EVENTS', transactionType: 'BUSINESS_EVENT', direction: 'OUTBOUND',
      transport: 'HTTP', endpointId: receiver.id, schemaVersion: 1, acknowledgement: 'EVENT_ID',
      timeoutSeconds: 5, maxAttempts: 3, initialRetrySeconds: 1,
    }, initialMatch)
    await command('POST', integration + '/subscriptions', { interfaceId: definition.id, eventType: 'shipment.confirmed', afterEventId: 0 })
    const host = await command('POST', scheduler + '/hosts', {
      code: 'LOCAL', environment: 'E2E', application: 'WAREHOUSEOS', capabilities: ['OUTBOX_DELIVERY'],
    })
    const job = await command('POST', scheduler + '/jobs', {
      code: 'E2E-DELIVERY', handler: 'OUTBOX_DELIVERY', hostId: host.id, parameters: {},
      priority: 10, timeoutSeconds: 25, graceSeconds: 30, maxAttempts: 2,
    })
    const dispatchStarted = performance.now()
    await command('POST', scheduler + '/jobs/' + job.id + '/run', { confirmed: true, reason: 'Verify shipment delivery' },
      { ...initialMatch, 'Idempotency-Key': randomUUID() })
    await page.goto('/integrator/deliveries' + scope)
    await expect.poll(async () => (await command('GET', integration + '/deliveries?type=shipment.confirmed')).items[0]?.status,
      { timeout: 35_000 }).toBe('ACKNOWLEDGED')
    if (measure) console.log('Verified scheduler to integration acknowledgement after ' +
      (performance.now() - dispatchStarted).toFixed(2) + ' ms including browser navigation and polling.')
    await page.getByLabel('Status', { exact: true }).selectOption('ACKNOWLEDGED')
    await expect(row(page, 'SIMULATED-TMS')).toContainText('ACKNOWLEDGED')
    expect((await command('GET', root + '/inventory-balances')).items.reduce((sum, stock) => sum + Number(stock.quantity), 0)).toBe(0)

    if (demo) {
      const origin = await createMaster('/addresses', { code: 'DEMO-ORIGIN', name: 'Synthetic origin',
        line1: '12 Demo Street', city: 'Pune', countryCode: 'IN' })
      await createMaster('/routes', { code: 'DEMO-ROUTE', name: 'Synthetic route', originAddressId: origin, destinationAddressId: address })
      const replenishment = await command('POST', root + '/purchase-orders', { code: 'DEMO-INCOMING', supplierId: supplier,
        expectedDate: day, lines: [{ itemId: item, uom: 'EA', quantity: '4' }] })
      const incoming = await command('GET', root + '/purchase-order-lines?parent=' + replenishment.id)
      await command('POST', root + '/asns', { code: 'DEMO-ASN', poId: replenishment.id, supplierId: supplier,
        expectedDate: day, shipmentReference: 'DEMO-INBOUND', lines: [{ poLineId: incoming.items[0].id, uom: 'EA', quantity: '4' }] })
      const support = '/api/v1/support/tenants/' + tenant + '/warehouses/' + warehouse
      const executions = await command('GET', scheduler + '/executions?q=E2E-DELIVERY')
      await command('POST', support + '/incidents', { category: 'SCHEDULER', severity: 'LOW', title: 'Synthetic scheduler review',
        description: 'Review the job that delivered the synthetic shipment event.', origin: 'MANUAL',
        affectedType: 'JOB_EXECUTION', affectedId: executions.items[0].id })
      await command('POST', support + '/incidents', { category: 'INTEGRATOR', severity: 'LOW', title: 'Synthetic integration review',
        description: 'Review the acknowledged shipment delivery in the Integrator.', origin: 'MANUAL' })
      console.log(`Demo ${demo} is scoped to tenant ${tenant} and warehouse ${warehouse}.`)
    }
  }
  if (measure) {
    await Promise.all(observedResponses)
    console.log('Synthetic signed write samples ' + JSON.stringify(writeSamples))
  }
  if (workload) {
    const report = await workload.finish()
    console.log('Synthetic mixed workload ' + JSON.stringify({ ...report, writes: writeSamples }))
    expect(report.samplingErrors).toBe(0)
    expect(report.samples.filter(([, status]) => status !== 200)).toEqual([])
    expect(writeSamples.filter(({ status }) => status < 200 || status > 299)).toEqual([])
  }
  await page.goto('/overview' + scope)
  await expect(page.getByRole('heading', { name: 'Warehouse overview' })).toBeVisible()
  const purchaseCount = (await command('GET', root + '/purchase-orders?size=1')).totalElements
  const purchaseMetric = page.getByRole('article').filter({ has: page.getByRole('heading', { name: 'Purchase orders' }) })
  await expect(purchaseMetric.locator('strong')).toHaveText(String(purchaseCount))
  const collapse = page.getByRole('button', { name: 'Collapse navigation' })
  await collapse.click()
  await expect(page.getByRole('button', { name: 'Expand navigation' })).toHaveAttribute('aria-expanded', 'false')
  await expect(page.getByRole('navigation', { name: 'Application' }).getByRole('link', { name: 'Inbound' })).toBeVisible()
  await page.getByRole('button', { name: 'Expand navigation' }).click()
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.getByRole('navigation', { name: 'Application' })).toBeHidden()
  await page.getByRole('button', { name: 'Open navigation' }).click()
  await expect(page.getByRole('navigation', { name: 'Application' }).getByRole('link', { name: 'Inventory' })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('navigation', { name: 'Application' })).toBeHidden()
  await page.setViewportSize({ width: 1280, height: 720 })
  const screenshots = process.env.WAREHOUSE_UI_SCREENSHOTS
  if (screenshots) {
    await page.evaluate(() => document.fonts.ready)
    await page.screenshot({ path: screenshots + '/workspace.png' })
    await page.goto('/master/items' + scope)
    await expect(row(page, 'LIVE-SKU')).toBeVisible()
    await page.evaluate(() => document.fonts.ready)
    await page.screenshot({ path: screenshots + '/item-master.png' })
  }
})

test('administers a durable health job through the authenticated Console', async ({ page, protectedApi: request }) => {
  test.skip(process.env.WAREHOUSE_E2E_OPERATIONS !== 'true', 'Provide the single-node Console verification worker.')
  test.setTimeout(180_000)
  const records = []
  const prefix = 'IN_E2E_' + randomUUID().slice(0, 8).toUpperCase()
  const tenant = await createFixture(request, records, '/api/v1/tenants', prefix, 'Console verification tenant')
  const company = await createFixture(request, records, '/api/v1/tenants/' + tenant + '/companies', 'CO', 'Company')
  const warehouse = await createFixture(request, records, '/api/v1/companies/' + company + '/warehouses', 'CONSOLE-WH', 'Console warehouse')
  const scope = '?tenant=' + tenant + '&warehouse=' + warehouse
  const backend = '/api/v1/console/tenants/' + tenant + '/warehouses/' + warehouse
  const host = await request.post(backend + '/hosts', { data: {
    code: 'LOCAL', environment: 'E2E', application: 'WAREHOUSEOS', capabilities: ['HEALTH_CHECK'],
  } })
  expect(host.status()).toBe(200)
  await page.goto('/console/jobs' + scope)
  await expect(page.locator('[data-navigation-id="CONSOLE_JOBS"]')).toBeVisible()
  await page.getByRole('button', { name: 'Create job', exact: true }).click()
  const create = page.getByRole('region', { name: 'Create job', exact: true })
  await create.getByLabel('Job code').fill('BROWSER-HEALTH')
  if (process.env.WAREHOUSE_E2E_AUTOMATION === 'true') {
    await expect(create.getByLabel('Installed handler', { exact: true }).locator('option[value="AUTOMATION_MONITOR"]')).toHaveCount(1)
  }
  await create.getByLabel('Installed handler', { exact: true }).selectOption('HEALTH_CHECK')
  await create.getByLabel('Assigned host', { exact: true }).selectOption((await host.json()).id)
  await create.getByRole('button', { name: 'Save changes' }).click()
  await expect(create).toBeHidden()
  await row(page, 'BROWSER-HEALTH').getByRole('button', { name: 'Run job now' }).click()
  const run = page.getByRole('region', { name: 'Run job now', exact: true })
  await run.getByLabel('Operational reason').fill('Measure local warehouse readiness')
  await run.getByLabel('Confirm this operation').check()
  await run.getByRole('button', { name: 'Save changes' }).click()
  await expect(run).toBeHidden()
  await expect.poll(async () => (await (await request.get(backend + '/executions?q=BROWSER-HEALTH')).json()).items[0]?.status,
    { timeout: 35_000 }).toBe('SUCCEEDED')
  await page.goto('/console/executions' + scope)
  await expect(row(page, 'BROWSER-HEALTH')).toContainText('SUCCEEDED')
  await page.goto('/console/health-results' + scope)
  await expect(row(page, 'DATABASE')).toContainText('PASS')
  await page.goto('/console/logs' + scope + '&service=scheduler')
  await expect(row(page, 'HANDLER_COMPLETED')).toBeVisible()
  await page.goto('/integrator/systems' + scope)
  await expect(page.getByRole('heading', { name: 'External Systems' })).toBeVisible()
  await page.getByRole('button', { name: 'Register external system', exact: true }).click()
  const system = page.getByRole('region', { name: 'Register external system', exact: true })
  await system.getByLabel('System code').fill('SIMULATED-ERP')
  await system.getByLabel('System name').fill('Local integration configuration')
  await system.getByRole('button', { name: 'Save changes' }).click()
  await expect(row(page, 'SIMULATED-ERP')).toBeVisible()

  await page.goto('/administration/settings' + scope, { waitUntil: 'commit', timeout: 30_000 })
  await expect(page.getByRole('heading', { name: 'Enterprise Administration' })).toBeVisible()
  await page.getByLabel('Value', { exact: true }).fill('120')
  await page.getByRole('button', { name: 'Publish setting' }).click()
  await expect(page.getByRole('cell', { name: '120', exact: true })).toBeVisible()
  await page.getByRole('link', { name: 'Policy history' }).click()
  await expect(page.getByLabel('Policy family')).toHaveValue('RECEIVING')
  await page.getByLabel('Policy family').selectOption('SHIPPING')
  const drafts = page.getByRole('region', { name: 'Policy drafts', exact: true })
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  const draft = drafts.getByRole('region', { name: 'Create policy draft', exact: true })
  await draft.getByLabel('Require seal', { exact: true }).check()
  await draft.getByRole('button', { name: 'Save changes' }).click()
  await drafts.locator('summary').filter({ hasText: /· Draft ·/ }).click()
  await drafts.getByRole('button', { name: 'Validate draft' }).click()
  await drafts.getByRole('region', { name: 'Validate policy draft', exact: true })
    .getByRole('button', { name: 'Save changes' }).click()
  await expect(page.getByText('No published records for this policy family.')).toBeVisible()
  await drafts.locator('summary').filter({ hasText: /· Validated ·/ }).click()
  await drafts.getByRole('button', { name: 'Activate draft' }).click()
  await drafts.getByRole('region', { name: 'Activate policy draft', exact: true })
    .getByRole('button', { name: 'Save changes' }).click()
  await expect(drafts.locator('summary').filter({ hasText: /· Active ·/ })).toBeVisible()
  await expect(page.getByText('Current revision 1', { exact: true })).toBeVisible()
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  await expect(draft.getByLabel('Require seal', { exact: true })).toBeChecked()
  await draft.getByRole('button', { name: 'Save changes' }).click()
  await drafts.locator('summary').filter({ hasText: /· Draft · Base revision 1/ }).click()
  await drafts.getByRole('button', { name: 'Retire draft' }).click()
  await drafts.getByRole('region', { name: 'Retire policy draft', exact: true })
    .getByRole('button', { name: 'Save changes' }).click()
  await expect(drafts.locator('summary').filter({ hasText: /· Retired ·/ })).toBeVisible()
  await expect(page.getByText('Current revision 1', { exact: true })).toBeVisible()

  const zone = await createFixture(request, records, '/api/v1/warehouses/' + warehouse + '/zones', 'PICK', 'Pick zone')
  const waves = backend.replace('/console/', '/waves/')
  expect((await request.put(waves + '/strategies', { headers: { 'If-Match': '"0"' }, data: {
    code: 'BROWSER-STRATEGY', ordering: 'FEFO', packaging: 'EACH', preferPickFace: false, consolidate: false,
    rules: [{ zoneId: zone, allowed: true, priority: 2 }],
  } })).status()).toBe(200)
  await page.getByLabel('Policy family').selectOption('ALLOCATION')
  await page.getByLabel('Policy code').fill('browser-strategy')
  await page.getByRole('button', { name: 'Show policy drafts' }).click()
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  await expect(draft.getByLabel('Zone', { exact: true })).toHaveValue(zone)
  await expect(draft.getByLabel('Zone priority')).toHaveValue('2')
  await draft.getByLabel('Zone priority').fill('3')
  await draft.getByRole('button', { name: 'Save changes' }).click()
  await drafts.locator('summary').filter({ hasText: /· Draft · Base revision 1/ }).click()
  await drafts.getByRole('button', { name: 'Validate draft' }).click()
  await drafts.getByRole('region', { name: 'Validate policy draft', exact: true })
    .getByRole('button', { name: 'Save changes' }).click()
  await drafts.locator('summary').filter({ hasText: /· Validated ·/ }).click()
  await drafts.getByRole('button', { name: 'Activate draft' }).click()
  await drafts.getByRole('region', { name: 'Activate policy draft', exact: true })
    .getByRole('button', { name: 'Save changes' }).click()
  await expect(page.getByText('Current revision 2 · BROWSER-STRATEGY', { exact: true })).toBeVisible()
  const result = await request.get(waves + '/strategies?q=BROWSER-STRATEGY')
  expect(result.status()).toBe(200)
  const latest = (await result.json()).items.find(item => Number(item.revision) === 2)
  expect(latest).toBeDefined()
  const savedRules = await request.get(waves + '/allocation-rules?parent=' + latest.id)
  expect(savedRules.status()).toBe(200)
  expect((await savedRules.json()).items).toEqual([expect.objectContaining({ zone_id: zone, allowed: true, priority: 3 })])

  async function publishCurrentDraft() {
    await draft.getByRole('button', { name: 'Save changes' }).click()
    await drafts.locator('summary').filter({ hasText: /· Draft ·/ }).click()
    await drafts.getByRole('button', { name: 'Validate draft' }).click()
    await drafts.getByRole('region', { name: 'Validate policy draft', exact: true })
      .getByRole('button', { name: 'Save changes' }).click()
    await drafts.locator('summary').filter({ hasText: /· Validated ·/ }).click()
    await drafts.getByRole('button', { name: 'Activate draft' }).click()
    await drafts.getByRole('region', { name: 'Activate policy draft', exact: true })
      .getByRole('button', { name: 'Save changes' }).click()
    await expect(drafts.locator('summary').filter({ hasText: /· Active ·/ })).toBeVisible()
  }
  const inbound = backend.replace('/console/', '/inbound/')
  expect((await request.post(inbound + '/putaway-strategies', { data: {
    code: 'BROWSER-PUTAWAY-1', ordering: 'PRIORITY', rules: [{ zoneId: zone, priority: 2 }],
  } })).status()).toBe(201)
  await page.getByLabel('Policy family').selectOption('PUTAWAY')
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  await expect(draft.getByLabel('Zone', { exact: true })).toHaveValue(zone)
  await expect(draft.getByLabel('Code', { exact: true })).toHaveValue('')
  await draft.getByLabel('Code', { exact: true }).fill('BROWSER-PUTAWAY-2')
  await draft.getByLabel('Ordering', { exact: true }).selectOption('CONSOLIDATE')
  await publishCurrentDraft()
  await expect(page.getByText('Current revision 2 · BROWSER-PUTAWAY-2', { exact: true })).toBeVisible()

  const storage = await createFixture(request, records, `/api/v1/warehouses/${warehouse}/zones/${zone}/locations`, 'FACE', 'Pick face')
  expect((await request.put(inbound + '/location-profiles/' + storage, { headers: { 'If-Match': '"0"' }, data: {
    kind: 'STORAGE', status: 'ACTIVE', capacity: '5', hazmatAllowed: false, priority: 1,
  } })).status()).toBe(200)
  await page.getByLabel('Policy family').selectOption('PICKING')
  await page.getByLabel('Location ID').fill(storage)
  await page.getByRole('button', { name: 'Show policy drafts' }).click()
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  await draft.getByLabel('Eligible pick face').check()
  await draft.getByLabel('Allocation priority').fill('2')
  await publishCurrentDraft()

  const controller = await request.post(backend.replace('/console/', '/automation/') + '/controllers', { data: {
    code: 'BROWSER-SCANNER', kind: 'SCANNER', status: 'ENABLED',
    heartbeatSeconds: 60, acknowledgementSeconds: 30, queueSeconds: 120,
  } })
  expect(controller.status()).toBe(200)
  await page.getByLabel('Policy family').selectOption('AUTOMATION')
  await page.getByLabel('Controller ID').fill((await controller.json()).id)
  await page.getByRole('button', { name: 'Show policy drafts' }).click()
  await drafts.getByRole('button', { name: 'Create policy draft' }).click()
  await expect(draft.getByLabel('Heartbeat interval in seconds')).toHaveValue('60')
  await draft.getByLabel('Heartbeat interval in seconds').fill('75')
  await publishCurrentDraft()

  await page.getByLabel('Policy family').selectOption('REPLENISHMENT')
  await page.getByRole('button', { name: 'Open the linked wave release policy drafts' }).click()
  await expect(page.getByLabel('Policy family')).toHaveValue('WAVE_RELEASE')
  await page.getByRole('link', { name: 'Maintenance status' }).click()
  await expect(page.getByRole('heading', { name: 'Maintenance status' })).toBeVisible()
  await page.getByRole('link', { name: 'System and database health' }).click()
  await expect(page.getByRole('heading', { name: 'Database diagnostics' })).toBeVisible()

  if (process.env.WAREHOUSE_E2E_COPILOT === 'true') {
    await page.getByRole('button', { name: 'AI Copilot', exact: true }).click()
    const copilot = page.getByLabel('AI Copilot', { exact: true })
    await expect(copilot.getByRole('combobox', { name: 'Copilot warehouse', exact: true })).toHaveValue(warehouse)
    await copilot.getByLabel('Ask the Copilot').fill('Show shipping policy history')
    await copilot.getByRole('button', { name: 'Send question' }).click()
    await copilot.getByRole('link', { name: 'Policy history', exact: true }).click()
    await expect(page.getByLabel('Policy family')).toHaveValue('SHIPPING')
    await expect(page.getByText('Current revision 1', { exact: true })).toBeVisible()
  }
})

test('creates outbound demand, previews selected orders and reviews a live import batch', async ({ page, protectedApi: request }) => {
  test.setTimeout(150_000)
  const records = []
  const prefix = 'OUT_E2E_' + randomUUID().slice(0, 8).toUpperCase()
  const tenant = await createFixture(request, records, '/api/v1/tenants', prefix, 'Outbound verification tenant')
  const company = await createFixture(request, records, '/api/v1/tenants/' + tenant + '/companies', 'CO', 'Company')
  const warehouse = await createFixture(request, records, '/api/v1/companies/' + company + '/warehouses', 'WH', 'Outbound warehouse')
  const master = '/api/v1/master/tenants/' + tenant
  async function add(endpoint, attributes) {
    const response = await request.post(master + endpoint, { data: { status: 'ACTIVE', attributes } })
    expect(response.status()).toBe(201)
    return (await response.json()).id
  }
  const address = await add('/addresses', {code: 'DEST', name: 'Delivery address', line1: '9 Market Road', city: 'Pune', countryCode: 'IN'})
  await add('/customers', { code: 'BUYER', name: 'Demand customer', addressId: address })
  const item = await add('/items', { code: 'DEMAND-SKU', name: 'Demand item', baseUom: 'EA', lotControlled: false,
    serialControlled: false, expirationRequired: false, hazmat: false, temperatureControlled: false, conveyable: true })
  await add('/items/' + item + '/warehouses/' + warehouse + '/assignments', { pickMode: 'EACH', replenishmentEnabled: false })
  const holdReason = await add('/reason-codes', {code: 'CHECK', name: 'Verify destination', transactionType: 'HOLD', requiresComment: true})
  const scope = '?tenant=' + tenant + '&warehouse=' + warehouse
  const day = new Date().toISOString().slice(0, 10)
  const later = new Date(Date.now() + 2 * 86_400_000).toISOString().slice(0, 10)
  const nav = page.getByRole('navigation', { name: 'Outbound', exact: true })
  await page.goto('/outbound/orders' + scope)

  async function edit(label, fill) {
    await page.getByRole('button', { name: label, exact: true }).click()
    const editor = page.getByRole('region', { name: label, exact: true })
    if (fill) await fill(editor)
    await editor.getByRole('button', { name: 'Save changes', exact: true }).click()
    await expect(editor).toBeHidden()
  }

  await edit('Create order', async editor => {
    await editor.getByLabel('Order code', { exact: true }).fill('BROWSER-DEMAND')
    await editor.getByLabel('Order type', { exact: true }).selectOption('CUSTOMER')
    await editor.getByLabel('Priority', { exact: true }).selectOption('HIGH')
    await editor.getByLabel('Service level', { exact: true }).selectOption('STANDARD')
    await editor.getByLabel('Customer', { exact: true }).selectOption('BUYER')
    await editor.getByLabel('Destination address', { exact: true }).selectOption('DEST')
    await editor.getByLabel('Seasonal event code').fill('WINTER')
    await editor.getByLabel('Requested ship date').fill(day)
    await editor.getByLabel('Late ship date').fill(later)
    await editor.getByLabel('Line reference').fill('1')
    await editor.getByLabel('Item', { exact: true }).selectOption('DEMAND-SKU')
    await editor.getByLabel('Requested UOM').fill('EA')
    await editor.getByLabel('Requested quantity').fill('7')
  })
  await edit('Validate order')
  await expect(row(page, 'BROWSER-DEMAND')).toContainText('OPEN')
  await edit('Place order hold', async editor => {
    await editor.getByLabel('Reason code', { exact: true }).selectOption(holdReason)
    await editor.getByLabel('Notes').fill('Review destination')
  })
  await nav.getByRole('link', { name: 'Order Holds', exact: true }).click()
  await expect(row(page, 'BROWSER-DEMAND')).toContainText('ACTIVE')
  await edit('Release order hold', editor => editor.getByLabel('Notes').fill('Destination confirmed'))
  await nav.getByRole('link', { name: 'Outbound Planner', exact: true }).click()
  await page.getByLabel('Order priority').fill('HIGH')
  await page.getByLabel('Event code').fill('WINTER')
  await page.getByRole('button', { name: 'Apply filters', exact: true }).click()
  await expect(page).toHaveURL(/priority=HIGH/)
  await page.getByRole('checkbox', {name: 'Select order BROWSER-DEMAND'}).check()
  await expect(page.getByRole('region', {name: 'Selected demand'})).toContainText('7 EA remaining')
  await page.getByRole('button', {name: 'Evaluate selected orders'}).click()
  await expect(page.getByRole('region', {name: 'Eligibility results'})).toContainText('No eligible stock')
  await row(page, 'BROWSER-DEMAND').getByRole('link', {name: 'BROWSER-DEMAND'}).click()
  await expect(page.getByRole('region', {name: 'Record details'})).toContainText('BROWSER-DEMAND')
  await nav.getByRole('link', { name: 'Order Import', exact: true }).click()
  await edit('Import JSON orders', async editor => {
    const make = (externalReference, item) => ({ externalReference, header: { type: 'CUSTOMER', priority: 'LOW', serviceLevel: 'STANDARD',
      customer: 'BUYER', destination: 'DEST', requestedShipDate: day, lateShipDate: later },
    lines: [{ lineReference: '1', item, uom: 'EA', quantity: '2' }] })
    await editor.getByLabel('Batch control reference').fill('BROWSER-IMPORT')
    await editor.getByLabel('JSON order array').fill(JSON.stringify([make('ERP-1','DEMAND-SKU'),make('ERP-2','UNKNOWN')]))
  })
  await nav.getByRole('link', { name: 'Import History', exact: true }).click()
  await expect(row(page, 'BROWSER-IMPORT')).toContainText('COMPLETED_WITH_ERRORS')
  await row(page, 'BROWSER-IMPORT').getByRole('button', { name: 'View record' }).click()
  await page.getByRole('region', { name: 'Record details' }).getByRole('link', { name: 'Import errors' }).click()
  await expect(row(page, 'ORDER_VALIDATION_FAILED')).toContainText('UNKNOWN')
})

test('maintains master data and views deterministic findings and audit history', async ({ page, protectedApi: request }) => {
  test.setTimeout(120_000)
  // These records retain their IDs when deactivated. The isolated test DB owner removes this run's prefix.
  const records = []
  const key = 'MD_E2E_' + randomUUID().slice(0, 8).toUpperCase()
  const tenant = await createFixture(request, records, '/api/v1/tenants', key, 'Master Data browser tenant')
  const company = await createFixture(request, records, '/api/v1/tenants/' + tenant + '/companies', 'CO', 'Company')
  const warehouse = await createFixture(request, records, '/api/v1/companies/' + company + '/warehouses',
    'MASTER_WAREHOUSE', 'Master data warehouse')
  const nav = page.getByRole('navigation', { name: 'Master data', exact: true })
  const sections = page.getByRole('navigation', { name: 'Item sections' })

  async function add(label, fill) {
    await page.getByRole('button', { name: 'Add ' + label, exact: true }).click()
    const editor = page.getByRole('region', { name: 'Add ' + label })
    await fill(editor)
    await editor.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(editor).toBeHidden()
    await expect(page.getByText('Record saved.', { exact: true })).toBeVisible()
  }

  await page.goto('/master/categories?tenant=' + tenant)
  await add('item category', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('FOOD')
    await editor.getByLabel('Name', { exact: true }).fill('Food')
  })
  await nav.getByRole('link', { name: 'Item Master', exact: true }).click()
  await add('item', async editor => {
    await editor.getByLabel('SKU').fill('RESERVE01')
    await editor.getByLabel('Item name').fill('Reserve stock')
    await editor.getByLabel('Base unit of measure').fill('EA')
    await editor.getByLabel('Category', { exact: true }).selectOption({ label: 'FOOD · active' })
  })
  await page.getByRole('searchbox', { name: 'Search' }).fill('Reserve')
  await page.getByRole('button', { name: 'Search', exact: true }).click()
  await row(page, 'RESERVE01').getByRole('link', { name: 'Open item' }).click()
  await expect(page.getByRole('heading', { name: 'General information', exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Edit item' }).click()
  const edit = page.getByRole('region', { name: 'Edit item', exact: true })
  await edit.getByLabel('Item name').fill('Reserve item')
  await edit.getByRole('button', { name: 'Save', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'RESERVE01 · Reserve item' })).toBeVisible()
  await sections.getByRole('button', { name: 'Units of measure' }).click()
  await add('unit', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('CS')
    await editor.getByLabel('Name', { exact: true }).fill('Case')
    await editor.getByLabel('Base units per unit').fill('20')
  })
  await add('unit', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('PLT')
    await editor.getByLabel('Name', { exact: true }).fill('Pallet')
    await editor.getByLabel('Base units per unit').fill('500')
  })
  await sections.getByRole('button', { name: 'Packaging', exact: true }).click()
  const eachSaved = page.waitForResponse(response => response.request().method() === 'POST'
    && new URL(response.url()).pathname.endsWith('/packaging'))
  await add('packaging tier', async editor => {
    const tier = editor.getByLabel('Packaging tier', { exact: true })
    await tier.selectOption('CASE')
    await editor.getByLabel('Unit of measure', { exact: true }).selectOption({ label: 'CS · active' })
    await tier.selectOption('EACH')
    await expect(editor.getByLabel('Unit of measure', { exact: true })).toHaveValue('EA (base unit)')
  })
  const eachResponse = await eachSaved
  expect((await eachResponse.json()).attributes).toMatchObject({ kind: 'EACH', uomId: null })
  await expect(row(page, 'EACH')).toContainText('EA (base unit)')
  const conversions = await request.get(new URL(eachResponse.url()).pathname.replace(/\/packaging$/, '/uoms'))
  expect(conversions.ok()).toBeTruthy()
  expect((await conversions.json()).items.map(unit => unit.attributes.code)).toEqual(['CS', 'PLT'])
  await add('packaging tier', async editor => {
    await editor.getByLabel('Packaging tier', { exact: true }).selectOption('CASE')
    await editor.getByLabel('Unit of measure', { exact: true }).selectOption({ label: 'CS · active' })
  })
  await add('packaging tier', async editor => {
    await editor.getByLabel('Packaging tier', { exact: true }).selectOption('PALLET')
    await editor.getByLabel('Unit of measure', { exact: true }).selectOption({ label: 'PLT · active' })
  })
  await expect(row(page, 'CASE')).toContainText('CS · Case')
  await expect(row(page, 'PALLET')).toContainText('PLT · Pallet')
  await sections.getByRole('button', { name: 'Dimensions' }).click()
  await add('dimensions', async editor => {
    await editor.getByLabel('Packaging tier').selectOption('EACH')
    await editor.getByLabel('Length (mm)').fill('100.123456')
    await editor.getByLabel('Width (mm)').fill('80')
    await editor.getByLabel('Height (mm)').fill('20')
    await editor.getByLabel('Weight (g)').fill('25')
  })
  await sections.getByRole('button', { name: 'Barcodes' }).click()
  await add('barcode', async editor => {
    await editor.getByLabel('Barcode type').selectOption('OTHER')
    await editor.getByLabel('Barcode', { exact: true }).fill('INTERNAL-001')
  })
  await sections.getByRole('button', { name: 'Warehouse configuration' }).click()
  await page.getByLabel('Configuration warehouse').selectOption(warehouse)
  await add('assignment', editor => editor.getByLabel('Pick mode').selectOption('EACH'))
  await sections.getByRole('button', { name: 'Storage rules' }).click()
  await add('storage rule', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('HANDLE')
    await editor.getByLabel('Name', { exact: true }).fill('Handle with care')
    await editor.getByLabel('Handling', { exact: true }).selectOption('FRAGILE')
  })
  await sections.getByRole('button', { name: 'Data quality' }).click()
  await expect(page.getByText('Add dimensions for CASE, PALLET.')).toBeVisible()
  await expect(page.getByText('Define EACH', { exact: false })).toHaveCount(0)
  await expect(page.getByText('Add an active warehouse configuration.')).toHaveCount(0)
  await sections.getByRole('button', { name: 'Audit history' }).click()
  const history = page.getByRole('region', { name: 'Item audit history' })
  const updated = history.getByRole('row')
    .filter({ has: page.getByRole('cell', { name: 'UPDATE', exact: true }) })
    .filter({ has: page.getByRole('cell', { name: 'item_master', exact: true }) })
  await updated.getByText('Inspect change').click()
  await expect(updated).toContainText('Reserve stock')
  await expect(updated).toContainText('Reserve item')
  await nav.getByRole('link', { name: 'Suppliers', exact: true }).click()
  await add('supplier', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('SUPPLY')
    await editor.getByLabel('Name', { exact: true }).fill('Warehouse supplier')
  })
  await expect(row(page, 'SUPPLY')).toContainText('Warehouse supplier')
  await nav.getByRole('link', { name: 'Reason Codes', exact: true }).click()
  await add('reason code', async editor => {
    await editor.getByLabel('Code', { exact: true }).fill('RECOUNT')
    await editor.getByLabel('Name', { exact: true }).fill('Recount required')
    await editor.getByLabel('Transaction type').selectOption('ADJUSTMENT')
  })
  await expect(row(page, 'RECOUNT')).toContainText('Recount required')
})
