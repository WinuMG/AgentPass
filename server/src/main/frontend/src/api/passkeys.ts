// The logged-in account's passkeys (server class lk.agentpass.authn.passkey.PasskeyRegistrationController).
import { apiDelete, apiGet } from './client.ts'

export interface PasskeyInfo {
  id: string
  name: string
  /** ISO-8601 */
  createdAt: string
  /** ISO-8601, or null when never used to log in */
  lastUsedAt: string | null
  /** Synced to the user's other devices (for example by a password manager). */
  backedUp: boolean
}

/** 401 not_logged_in. */
export function listPasskeys(): Promise<PasskeyInfo[]> {
  return apiGet('/api/account/passkeys')
}

/** 204; 404 not_found; 409 last_login_method. */
export function deletePasskey(id: string): Promise<void> {
  return apiDelete(`/api/account/passkeys/${encodeURIComponent(id)}`)
}
