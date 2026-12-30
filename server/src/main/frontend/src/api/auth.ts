// Typed calls to the AgentPass authentication API (server package lk.agentpass.authn).
import { apiGet, apiPost } from './client.ts'

export interface SignupInput {
  email: string
  password: string
  confirmPassword: string
}

/** Where a login should end besides the default: only "console" (the admin console) exists. */
export type LoginTarget = 'console'

export interface LoginInput {
  email: string
  password: string
  /** "console" when the login started from the admin console; the server decides the address. */
  to?: LoginTarget
}

export interface Account {
  email: string
  /** ISO-8601 time of this session's login. */
  authTime: string
  /** "password", "password+totp" or "passkey". */
  loginMethod: string
  /** Two-step verification (an authenticator app code after the password) is on. */
  totpEnabled: boolean
  /** An administrator. Developers and auditors are not, but have a consoleUrl too. */
  admin: boolean
  /** Where the admin console is; only for accounts with a console role, otherwise null. */
  consoleUrl: string | null
  /** AI agents allowed to act for the user right now (the Connected agents page). */
  connectedAgents: number
  /** Agent requests waiting for the user's OK (the Approvals page). */
  approvalsWaiting: number
}

/** 201 on success; 400 validation_failed (with errors per field); 409 email_taken. */
export function signup(input: SignupInput): Promise<{ email: string }> {
  return apiPost('/api/auth/signup', input)
}

/** 200 with where to go next; 401 invalid_credentials; 429 too_many_attempts. */
export function login(input: LoginInput): Promise<{ next: string }> {
  return apiPost('/api/auth/login', input)
}

export function logout(): Promise<void> {
  return apiPost('/api/auth/logout')
}

/** 401 not_logged_in when there is no session. */
export function getAccount(): Promise<Account> {
  return apiGet('/api/account')
}
