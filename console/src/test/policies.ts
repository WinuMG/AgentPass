import type { PolicyOptions, PolicyView } from '../api/policies.ts'

/** What GET /admin/api/policies/options answers. */
export const POLICY_OPTIONS: PolicyOptions = {
  actions: [
    { name: 'search_doctors', scope: 'doctors:read', canAskApproval: false },
    { name: 'book_appointment', scope: 'appointments:book', canAskApproval: true },
    { name: 'pay', scope: 'payments:write', canAskApproval: false },
  ],
  scopes: [
    { name: 'doctors:read', description: 'See the list of doctors' },
    { name: 'medicine:order', description: 'Order medicine for you' },
  ],
}

export function policy(overrides: Partial<PolicyView> = {}): PolicyView {
  return {
    id: '22222222-2222-2222-2222-222222222222',
    name: 'Bookings need a yes',
    type: 'ACTION_APPROVAL',
    config: { actions: ['book_appointment'] },
    appliesToAll: false,
    agents: [{ id: '11111111-1111-1111-1111-111111111111', name: 'MediBot' }],
    enabled: true,
    readable: true,
    version: 3,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-02T10:00:00Z',
    ...overrides,
  }
}
