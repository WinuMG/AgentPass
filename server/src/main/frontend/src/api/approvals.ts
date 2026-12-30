// Approving an AI agent's risky action (CIBA, FR-13; server class lk.agentpass.ciba.ApprovalsController).
import { apiGet, apiPost } from './client.ts'

export interface ApprovalScope {
  name: string
  /** Plain words, e.g. "Make payments for you". */
  description: string
  /** Risky: the reason this needs the user's own approval. */
  risky: boolean
}

export type ApprovalStatus = 'pending' | 'approved' | 'denied'

/** The one payment a request is for (RFC 9396), exactly as the token will carry it. */
export interface ApprovalPayment {
  orderId: string
  /** Whole units of `currency`, e.g. 2500. */
  amount: number
  currency: string
  payee: string
}

/** The one booking a request is for, exactly as the token will carry it. */
export interface ApprovalAppointment {
  doctor: string
  /** The clinic's own time with its offset, "2027-01-11T10:00:00+05:30". Never change it to the phone's time zone. */
  startsAt: string
}

/** One request from an agent, waiting for (or past) the user's decision. */
export interface Approval {
  id: string
  agentName: string
  /** The agent's exact words, e.g. "Pay LKR 2,500 to City Pharmacy". Shown as plain text only. */
  bindingMessage: string
  scopes: ApprovalScope[]
  /** The API the agent will use, e.g. "https://mcp.medibot.local". */
  resource: string
  status: ApprovalStatus
  /** ISO-8601 */
  expiresAt: string
  /** By the server's clock when it answered; count down from here, not from the phone's clock. */
  secondsLeft: number
  /** The exact payment approved, when the agent named one; null otherwise. */
  payment: ApprovalPayment | null
  /** The exact booking approved, when it is one; null otherwise. */
  appointment: ApprovalAppointment | null
}

/** The requests waiting for the user, newest first. 401 not_logged_in. */
export function listApprovals(): Promise<Approval[]> {
  return apiGet('/api/approvals')
}

/** 404 not_found when it ended, never existed, or is someone else's. */
export function getApproval(id: string): Promise<Approval> {
  return apiGet(`/api/approvals/${encodeURIComponent(id)}`)
}

/**
 * 403 passkey_required (approve without a fresh passkey confirmation), 404 not_found, 409 already_decided or
 * no_longer_valid.
 */
export function decideApproval(id: string, decision: 'approve' | 'deny'): Promise<{ status: ApprovalStatus }> {
  return apiPost(`/api/approvals/${encodeURIComponent(id)}`, { decision })
}
