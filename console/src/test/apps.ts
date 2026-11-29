import type { ClientView, Options } from '../api/clients.ts'

/** What GET /admin/api/clients/options answers. */
export const OPTIONS: Options = {
  scopes: [
    { name: 'openid', description: 'Confirm who you are', userOnly: true },
    { name: 'profile', description: 'See your name', userOnly: true },
    { name: 'email', description: 'See your email address', userOnly: true },
    { name: 'doctors:read', description: 'See the list of doctors', userOnly: false },
  ],
  grantTypes: ['authorization_code', 'refresh_token', 'client_credentials'],
}

export function app(overrides: Partial<ClientView> = {}): ClientView {
  return {
    id: 'demo-app',
    name: 'Demo app',
    type: 'confidential',
    redirectUris: ['http://localhost:3000/callback', 'https://app.example.com/cb'],
    allowedScopes: ['openid', 'email'],
    grantTypes: ['authorization_code', 'refresh_token'],
    requirePkce: true,
    agent: false,
    dynamic: false,
    registeredIp: null,
    createdAt: '2026-11-01T10:00:00Z',
    ...overrides,
  }
}
