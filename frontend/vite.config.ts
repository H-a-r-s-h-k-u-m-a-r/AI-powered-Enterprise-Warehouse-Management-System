import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'WAREHOUSE_BACKEND_ORIGIN')
  const backend = env.WAREHOUSE_BACKEND_ORIGIN || 'http://127.0.0.1:8080'

  return {
    plugins: [react()],
    server: {
      host: '127.0.0.1',
      port: 5173,
      strictPort: true,
      proxy: {
        '/actuator/health': backend,
        '/api/v1': backend,
      },
    },
  }
})
