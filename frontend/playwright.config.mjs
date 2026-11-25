import { defineConfig } from '@playwright/test'

const baseURL = process.env.WAREHOUSE_E2E_URL
if (!baseURL) throw new Error('Set WAREHOUSE_E2E_URL to the Vite server connected to the test database.')

export default defineConfig({
  testDir: './e2e',
  workers: 1,
  timeout: 60_000,
  use: {
    baseURL,
    channel: process.env.WAREHOUSE_E2E_BROWSER || 'msedge',
    trace: 'retain-on-failure',
  },
})
