import { defineConfig } from '@playwright/test'
import { isNgrokDemoOrigin } from './e2e/fixtures/public-demo-origin.mjs'

const baseURL = process.env.WAREHOUSE_E2E_URL
if (!baseURL) throw new Error('Set WAREHOUSE_E2E_URL to the Vite server connected to the test database.')
if (!process.env.WAREHOUSE_E2E_USERNAME || !process.env.WAREHOUSE_E2E_PASSWORD) {
  throw new Error('Provide the dedicated Keycloak test username and password as environment variables.')
}

export default defineConfig({
  testDir: './e2e',
  reporter: [['list'], ['json', { outputFile: 'test-results/summary.json' }]],
  workers: 1,
  timeout: 90_000,
  expect: { timeout: 10_000 },
  use: {
    baseURL,
    extraHTTPHeaders: isNgrokDemoOrigin(baseURL) ? { 'ngrok-skip-browser-warning': '1' } : undefined,
    channel: process.env.WAREHOUSE_E2E_BROWSER || 'msedge',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
})
