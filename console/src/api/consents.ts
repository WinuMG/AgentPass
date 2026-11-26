// Agent consents in the Admin API (server class lk.agentpass.admin.AdminConsentController).
import { adminGet, adminPost } from './client.ts'
import type { Page } from './users.ts'

export type ConsentStatus = 'active' | 'revoked' | 'expired'

export interface ConsentView {
  id: string
  userId: string
  userEmail: string
  agentId: string
  agentName: string
  agentClientId: string
  scopes: string[]
  /** ISO-8601 */
  createdAt: string
  /** ISO-8601 */
  expiresAt: string
  /** ISO-8601, or null */
  revokedAt: string | null
  status: ConsentStatus
}

export const CONSENT_PAGE_SIZE = 20

export function listConsents(
  status: 'active' | 'all',
  search: string,
  page: number,
  signal?: AbortSignal,
): Promise<Page<ConsentView>> {
  const query = new URLSearchParams({ status, search, page: String(page), size: String(CONSENT_PAGE_SIZE) })
  return adminGet(`/consents?${query.toString()}`, signal)
}

export const revokeConsent = (id: string) => adminPost(`/consents/${encodeURIComponent(id)}/revoke`)
