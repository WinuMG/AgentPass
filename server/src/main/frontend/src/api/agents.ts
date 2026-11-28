// The user's connected AI agents (server class lk.agentpass.consents.AccountAgentsController).
import { apiGet, apiPost } from './client.ts'

export interface AgentScope {
  name: string
  /** Plain words, e.g. "Book appointments for you". */
  description: string
}

/** One agent that may act for the user right now. */
export interface ConnectedAgent {
  consentId: string
  agentName: string
  /** Who answers for the agent; null if that account is gone. */
  ownerEmail: string | null
  /** What it may do for the user. */
  scopes: AgentScope[]
  /** What it still asks about each time. */
  riskyScopes: AgentScope[]
  /** ISO-8601 */
  grantedAt: string
  /** ISO-8601 */
  expiresAt: string
  /** False while an administrator has paused the agent. */
  agentActive: boolean
}

/** 401 not_logged_in. */
export function listConnectedAgents(): Promise<ConnectedAgent[]> {
  return apiGet('/api/account/agents')
}

/** 204; 404 when it is not (or no longer) one of the user's agents. */
export function revokeConnectedAgent(consentId: string): Promise<void> {
  return apiPost(`/api/account/agents/${encodeURIComponent(consentId)}/revoke`)
}
