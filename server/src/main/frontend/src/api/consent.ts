// Typed calls to the consent API (server class lk.agentpass.oauth.ConsentController).
import { apiGet, apiPost } from './client.ts'

export interface ConsentScope {
  name: string
  /** Plain words, e.g. "See your email address". */
  description: string
}

export interface ConsentRequest {
  /** Sent back with the answer, so it applies to the request shown on screen. */
  requestId: string
  clientName: string
  scopes: ConsentScope[]
}

export type ConsentDecision = 'allow' | 'deny'

/** 401 not_logged_in; 404 no_pending_request. */
export function getConsent(): Promise<ConsentRequest> {
  return apiGet('/api/consent')
}

/** 200 with the app URL to go to; 404 no_pending_request; 409 consent_changed. */
export function decideConsent(requestId: string, decision: ConsentDecision): Promise<{ redirect: string }> {
  return apiPost('/api/consent', { requestId, decision })
}
