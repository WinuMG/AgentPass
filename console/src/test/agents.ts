import type { AgentDetail, AgentLimit, AgentOptions, AgentView } from '../api/agents.ts'

/** What GET /admin/api/agents/options answers. */
export const AGENT_OPTIONS: AgentOptions = {
  scopes: [
    { name: 'openid', description: 'Confirm who you are', userOnly: true, canBeRisky: false, alwaysRisky: false },
    { name: 'doctors:read', description: 'See the list of doctors', userOnly: false, canBeRisky: true, alwaysRisky: false },
    { name: 'appointments:book', description: 'Book appointments for you', userOnly: false, canBeRisky: true, alwaysRisky: false },
    { name: 'payments:write', description: 'Make payments for you', userOnly: false, canBeRisky: true, alwaysRisky: true },
  ],
  resources: [
    {
      uri: 'https://mcp.medibot.local',
      name: 'MediBot tools',
      scopes: ['doctors:read', 'appointments:book', 'payments:write'],
    },
  ],
}

export function agent(overrides: Partial<AgentView> = {}): AgentView {
  return {
    id: '11111111-1111-1111-1111-111111111111',
    name: 'MediBot',
    clientId: 'agent-medibot-x7k2',
    ownerUserId: '00000000-0000-0000-0000-000000000002',
    ownerEmail: 'kasun@example.com',
    allowedScopes: ['openid', 'doctors:read', 'payments:write'],
    riskyScopes: ['payments:write'],
    allowedResources: ['https://mcp.medibot.local'],
    redirectUris: ['http://localhost:3000/callback'],
    expiresAt: '2026-12-31T18:29:59Z',
    status: 'active',
    createdAt: '2026-11-30T10:00:00Z',
    ...overrides,
  }
}

export function limit(overrides: Partial<AgentLimit> = {}): AgentLimit {
  return { enabled: true, perMinute: 60, version: 0, used: 0, resetsAt: null, ...overrides }
}

/** What GET /admin/api/agents/{id} answers. */
export function agentDetail(overrides: Partial<AgentDetail> = {}): AgentDetail {
  return { ...agent(), policies: [], limit: limit(), ...overrides }
}
