// Two-step verification with an authenticator app (server package lk.agentpass.authn.totp).
import { apiPost } from './client.ts'

export interface TotpSetup {
  /** The secret in groups of four, for typing into the app by hand. */
  secret: string
  /** The link the QR code carries. */
  otpauthUri: string
}

/** The QR code of the setup in progress; a real URL because the page's CSP does not allow data: images. */
export const TOTP_QR_URL = '/api/account/totp/qr'

/** 403 reauth_required; 409 totp_already_enabled. */
export function startTotpSetup(): Promise<TotpSetup> {
  return apiPost('/api/account/totp/start')
}

/** 400 invalid_code (try again) or setup_expired (start again). */
export function confirmTotp(code: string): Promise<{ totpEnabled: boolean }> {
  return apiPost('/api/account/totp/confirm', { code })
}

/** 204; 400 invalid_code; 429 too_many_attempts. */
export function disableTotp(code: string): Promise<void> {
  return apiPost('/api/account/totp/disable', { code })
}

/** The second step of a password login: 200 {next}; 401 invalid_code, mfa_restart or mfa_expired; 429. */
export function verifyLoginCode(code: string): Promise<{ next: string }> {
  return apiPost('/api/auth/mfa/totp', { code })
}

export const CODE_MISSING = 'Enter the 6-digit code from your authenticator app.'

/** The six digits the user typed, with or without spaces; null for anything else. */
export function readCode(value: string): string | null {
  const digits = value.replace(/\s/g, '')
  return /^\d{6}$/.test(digits) ? digits : null
}
