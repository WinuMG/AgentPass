// The audit log in the Admin API (server classes lk.agentpass.admin.AdminAuditController and audit.AuditQueries).
import { adminGet } from './client.ts'
import type { Page } from './users.ts'

export type AuditResult = 'success' | 'failure' | 'denied' | 'blocked'

export interface AuditRow {
  id: number
  /** ISO-8601 */
  time: string
  type: string
  userId: string | null
  /** null when there is no user, or the account was deleted */
  userEmail: string | null
  agentId: string | null
  /** null when there is no agent, or it was deleted */
  agentName: string | null
  clientId: string | null
  scopes: string[]
  ip: string | null
  result: AuditResult
  /** Only whitelisted keys (never a secret, token or code). */
  details: Record<string, unknown>
  /** The request that wrote it, as in the server's log lines; null for scheduled jobs and older rows. */
  correlationId: string | null
}

export interface AuditOptions {
  types: string[]
  results: AuditResult[]
}

export interface AuditFilter {
  /** One row. */
  id?: string
  type?: string
  userId?: string
  agentId?: string
  /** ISO-8601, inclusive */
  from?: string
  /** ISO-8601, inclusive */
  to?: string
  result?: string
}

export const AUDIT_PAGE_SIZE = 50

export function searchAudit(
  filter: AuditFilter,
  page: number,
  signal?: AbortSignal,
  size = AUDIT_PAGE_SIZE,
): Promise<Page<AuditRow>> {
  const query = new URLSearchParams({ page: String(page), size: String(size) })
  for (const [name, value] of Object.entries(filter)) {
    if (value) {
      query.set(name, value)
    }
  }
  return adminGet(`/audit?${query.toString()}`, signal)
}

/** Only how many events match. */
export const countAudit = (filter: AuditFilter, signal?: AbortSignal) =>
  searchAudit(filter, 0, signal, 1).then((found) => found.total)

export const getAuditOptions = (signal?: AbortSignal) => adminGet<AuditOptions>('/audit/options', signal)

/** Plain words for each event; an event the console does not know yet shows its name. */
const EVENT_TEXT: Record<string, string> = {
  'user.registered': 'Account created',
  'user.signup_rate_limited': 'Too many sign-ups',
  'login.success': 'Logged in',
  'login.failure': 'Login failed',
  'login.rate_limited': 'Too many login attempts',
  'passkey.registered': 'Passkey added',
  'passkey.deleted': 'Passkey removed',
  'totp.enabled': '2-step turned on',
  'totp.disabled': '2-step turned off',
  'token.issued': 'Token issued',
  'token.revoked': 'Token revoked',
  'refresh_token.reuse_detected': 'Refresh token reused',
  'authorization_code.reuse_detected': 'Login code reused',
  'agent.registered': 'Agent registered',
  'agent.suspended': 'Agent suspended',
  'agent.limit_changed': 'Agent limit changed',
  'agent.limit_reached': 'Agent reached its limit',
  'agent.activated': 'Agent activated',
  'agent.secret_rotated': 'Agent secret rotated',
  'agent.deleted': 'Agent deleted',
  'consent.granted': 'Agent allowed',
  'consent.denied': 'Agent not allowed',
  'consent.revoked': 'Permission revoked',
  'token.exchanged': 'Agent got a token',
  'token.exchange_denied': 'Agent refused a token',
  'ciba.requested': 'Agent asked for approval',
  'ciba.request_denied': 'Approval request refused',
  'ciba.approved': 'User approved',
  'ciba.denied': 'User denied',
  'mcp.access_granted': 'Tool call allowed',
  'mcp.access_denied': 'Tool call blocked',
  'mcp.approval_required': 'Tool call waits for an approval',
  'policy.created': 'Policy created',
  'policy.changed': 'Policy changed',
  'policy.retired': 'Policy ended',
  'client.registered': 'App registered itself',
  'client.auth_rate_limited': 'Too many wrong app secrets',
  'admin.client_created': 'App created',
  'admin.client_updated': 'App changed',
  'admin.client_secret_rotated': 'App secret rotated',
  'admin.client_deleted': 'App deleted',
  'admin.user_disabled': 'Account disabled',
  'admin.user_enabled': 'Account enabled',
  'admin.user_deleted': 'Account deleted',
  'admin.totp_reset': '2-step reset by admin',
  'key.created': 'Signing key created',
  'key.promoted': 'Signing key changed',
  'key.deleted': 'Signing key deleted',
}

export const eventText = (type: string) => EVENT_TEXT[type] ?? type

export const RESULT_TEXT: Record<AuditResult, string> = {
  success: 'OK',
  failure: 'Failed',
  denied: 'Denied',
  blocked: 'Blocked',
}
