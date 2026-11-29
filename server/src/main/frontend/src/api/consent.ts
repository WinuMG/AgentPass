// Typed calls to the consent API (server class lk.agentpass.oauth.ConsentController).
import { apiGet, apiPost } from './client.ts'

export interface ConsentScope {
  name: string
  /** Plain words, e.g. "See your email address". */
  description: string
}

/** An app asks to log the user in. */
export interface AppConsent {
  kind: 'app'
  /** Sent back with the answer, so it applies to the request shown on screen. */
  requestId: string
  clientName: string
  scopes: ConsentScope[]
  /** The app registered itself (POST /register): nobody checked who made it, so its name proves nothing. */
  dynamic: boolean
  /** For such an app: where the user is sent back to ("127.0.0.1:51234"), which the name cannot fake. */
  returnHost: string | null
  /** The API the app's token will be for (RFC 8707), e.g. "https://mcp.medibot.local"; null for the app itself. */
  resource: string | null
  /** That API's name for people, e.g. "MediBot tools". */
  resourceName: string | null
}

/** An AI agent asks to act for the user, for a while (FR-11). */
export interface AgentConsent {
  kind: 'agent'
  requestId: string
  agentName: string
  /** Who answers for the agent; null if that account is gone. */
  ownerEmail: string | null
  /** What the user is asked to allow. Never a risky action. */
  scopes: ConsentScope[]
  /** Actions the agent asks about every single time; they cannot be allowed here. */
  riskyScopes: ConsentScope[]
  /** Shortest first, e.g. ["1h", "1d", "7d"]. */
  durations: string[]
}

export type ConsentRequest = AppConsent | AgentConsent

export type ConsentDecision = 'allow' | 'deny'

/** 401 not_logged_in; 404 no_pending_request; 409 agent_unavailable. */
export function getConsent(): Promise<ConsentRequest> {
  return apiGet('/api/consent')
}

/**
 * 200 with the URL to go to; 400 invalid_duration (agents); 404 no_pending_request; 409 consent_changed.
 *
 * @param duration for an agent: one of the offered durations
 */
export function decideConsent(
  requestId: string,
  decision: ConsentDecision,
  duration?: string,
): Promise<{ redirect: string }> {
  return apiPost('/api/consent', duration === undefined ? { requestId, decision } : { requestId, decision, duration })
}
