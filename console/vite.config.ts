/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// The AgentPass server in development (AGENTPASS_URL=http://localhost:8090 npm run dev when 8080 is taken).
const agentpass = process.env.AGENTPASS_URL ?? 'http://localhost:8080'

// The console talks to the AgentPass Admin API. In development Vite forwards /admin/api and /api (the CSRF cookie
// endpoint) to the Spring Boot server, so the browser sees one site: the session cookie is sent and there is no
// CORS. The admin API never allows CORS with cookies, so in production the console must be served from the same
// site as AgentPass.
export default defineConfig(({ command }) => ({
  // Built, the console lives under /console/ on AgentPass's own address (console/nginx, deploy/helm): the login cookie
  // only reaches pages on that host. The dev server stays at the root of its own port.
  base: command === 'build' ? '/console/' : '/',
  plugins: [react()],
  define: {
    // Where the "Open AgentPass login" link points; VITE_AGENTPASS_LOGIN_URL wins when set (production builds).
    'import.meta.env.VITE_AGENTPASS_LOGIN_URL': JSON.stringify(
      process.env.VITE_AGENTPASS_LOGIN_URL ?? `${agentpass}/login`,
    ),
  },
  build: {
    // Never turn a small picture into a data: address: the Content-Security-Policy (default-src 'self') blocks those.
    assetsInlineLimit: 0,
  },
  server: {
    port: 5173,
    proxy: {
      '/admin/api': agentpass,
      '/api': agentpass,
    },
  },
  test: {
    environment: 'jsdom',
    // Generous for slow CI machines; a hanging test still fails.
    testTimeout: 20000,
    setupFiles: ['./src/test/setup.ts'],
    restoreMocks: true,
    unstubGlobals: true,
  },
}))
