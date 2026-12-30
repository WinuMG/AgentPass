// What AgentPass stopped (server class lk.agentpass.admin.AdminSecurityController).
import type { AuditRow } from './audit.ts'
import { adminGet } from './client.ts'
import type { Page } from './users.ts'

/** The events the Security page is about. */
export const SECURITY_EVENTS = ['mcp.access_denied', 'agent.limit_reached', 'agent.suspended'] as const

export interface SecuritySummary {
  /** ISO-8601, both inclusive: the audit log shows the same rows for the same time. */
  from: string
  to: string
  refusedCalls: number
  limitsReached: number
  suspensions: number
  /** The agents with the most refused calls, most first. */
  agents: { agentId: string; agentName: string | null; count: number }[]
}

export const SECURITY_PAGE_SIZE = 20

/** @param from ISO-8601, at most 30 days ago */
export const getSecuritySummary = (from: string, signal?: AbortSignal) =>
  adminGet<SecuritySummary>(`/security/summary?${new URLSearchParams({ from }).toString()}`, signal)

/** @param period the one the summary answered (without `to`: until now), so the rows are the counted ones however long the page stays open */
export function getSecurityEvents(
  { from, to }: { from: string; to?: string },
  type: string,
  page: number,
  signal?: AbortSignal,
): Promise<Page<AuditRow>> {
  const query = new URLSearchParams({ from, page: String(page), size: String(SECURITY_PAGE_SIZE) })
  if (to) {
    query.set('to', to)
  }
  if (type) {
    query.set('type', type)
  }
  return adminGet(`/security/events?${query.toString()}`, signal)
}
