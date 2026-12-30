/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// The user pages are served by the AgentPass server in production (Maven copies dist/ into classpath:/static).
// In development, open http://localhost:5174 and Vite forwards the API to the Spring Boot server on :8080, so the
// browser still sees a single origin and the session + CSRF cookies just work.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5174,
    strictPort: true,
    proxy: {
      '/api': 'http://localhost:8080',
      '/authorize': 'http://localhost:8080',
    },
  },
  build: {
    // Never turn a small picture into a data: address: the Content-Security-Policy (default-src 'self') blocks those.
    assetsInlineLimit: 0,
    outDir: 'dist',
    emptyOutDir: true,
  },
  test: {
    environment: 'jsdom',
    // Generous for slow CI machines; a hanging test still fails.
    testTimeout: 20000,
    setupFiles: ['./src/test/setup.ts'],
    restoreMocks: true,
    unstubGlobals: true,
  },
})
