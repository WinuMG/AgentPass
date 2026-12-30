// The session of whoever uses the console. It belongs to AgentPass, not to the Admin API (server class lk.agentpass.authn.LoginController).
import { post } from './client.ts'

/** Ends the login everywhere in this browser: the console and the account pages share it. */
export const logout = () => post('/api/auth/logout')
