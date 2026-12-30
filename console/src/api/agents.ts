// AI agents in the Admin API (server class lk.agentpass.admin.AdminAgentController).
import { adminDelete, adminGet, adminPost } from './client.ts'
import type { AgentPolicy } from './policies.ts'

export type AgentStatus = 'active' | 'suspended' | 'revoked' | 'expired'

export interface AgentView {
  id: string
  name: string
  clientId: string
  ownerUserId: string
  /** Null if the owner's account is gone. */
  ownerEmail: string | null
  allowedScopes: string[]
  /** Actions the user approves one at a time; always among allowedScopes. */
  riskyScopes: string[]
  /** The APIs it may get delegated tokens for (Token Exchange). */
  allowedResources: string[]
  redirectUris: string[]
  /** ISO-8601 */
  expiresAt: string
  status: AgentStatus
  /** ISO-8601 */
  createdAt: string
}

/** One agent on its own page, with the policies for it. */
export interface AgentDetail extends AgentView {
  policies: AgentPolicy[]
}

/** The answer to register / rotate. The secret is shown once and must never be stored anywhere. */
export interface AgentSecret {
  agent: AgentView
  clientSecret: string
}

export interface AgentScopeOption {
  name: string
  description: string
  /** openid, profile, email: never risky. */
  userOnly: boolean
  canBeRisky: boolean
  /** The user approves every single use; the server refuses the agent when it is not risky. */
  alwaysRisky: boolean
}

/** An API AgentPass issues tokens for (agentpass.resources on the server). */
export interface ResourceOption {
  uri: string
  /** For people, e.g. "MediBot tools". */
  name: string
  scopes: string[]
}

export interface AgentOptions {
  scopes: AgentScopeOption[]
  /** The APIs an agent's delegated tokens can be for. */
  resources: ResourceOption[]
}

export interface NewAgent {
  name: string
  ownerUserId: string
  allowedScopes: string[]
  riskyScopes: string[]
  redirectUris: string[]
  /** ISO-8601 instant */
  expiresAt: string
  allowedResources: string[]
}

const path = (id: string) => `/agents/${encodeURIComponent(id)}`

export const listAgents = (signal?: AbortSignal) => adminGet<AgentView[]>('/agents', signal)
/** 404 for somebody else's agent, when the person sees only their own. */
export const getAgent = (id: string, signal?: AbortSignal) => adminGet<AgentDetail>(path(id), signal)
export const getAgentOptions = (signal?: AbortSignal) => adminGet<AgentOptions>('/agents/options', signal)
export const registerAgent = (agent: NewAgent) => adminPost<AgentSecret>('/agents', agent)
/** The kill switch; the reason goes into the audit log. */
export const suspendAgent = (id: string, reason: string) => adminPost(`${path(id)}/suspend`, { reason })
export const activateAgent = (id: string) => adminPost(`${path(id)}/activate`)
export const rotateAgentSecret = (id: string) => adminPost<AgentSecret>(`${path(id)}/secret`)
export const deleteAgent = (id: string) => adminDelete(path(id))
