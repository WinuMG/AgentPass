import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// The console talks to the AgentPass Admin API; in dev, Vite proxies it to the Spring Boot server.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/admin/api': 'http://localhost:8080',
    },
  },
})
