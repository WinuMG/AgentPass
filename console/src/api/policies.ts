// Policies in the Admin API (server class lk.agentpass.admin.AdminPolicyController).
import { adminDelete, adminGet, adminPost, adminPut } from './client.ts'

export type PolicyType = 'SCOPE_RESTRICTION' | 'TIME_WINDOW' | 'ACTION_APPROVAL'

export interface ScopeRestriction {
  scopes: string[]
}
export interface TimeWindow {
  actions: string[]
  /** "08:00", included */
  start: string
  /** "18:00", not included; before `start` when the window passes midnight */
  end: string
  /** For example "Asia/Colombo" */
  timeZone: string
}
export interface ActionApproval {
  actions: string[]
}
export type PolicyConfig = ScopeRestriction | TimeWindow | ActionApproval

/** A policy as the page of an agent shows it: not which other agents it is for. */
export interface AgentPolicy {
  id: string
  name: string
  type: PolicyType
  /** Matches `type`, but only when `readable`: somebody may have changed it in the database. */
  config: PolicyConfig
  appliesToAll: boolean
  enabled: boolean
  /** False when the settings make no sense: the policy then refuses everything. */
  readable: boolean
}

export interface PolicyView extends AgentPolicy {
  /** Empty when it is for every agent. */
  agents: { id: string; name: string }[]
  /** Goes up with every change; a change names the version it is based on. */
  version: number
  /** ISO-8601 */
  createdAt: string
  updatedAt: string
}

export interface PolicyDraft {
  name: string
  type: PolicyType
  config: PolicyConfig
  appliesToAll: boolean
  agentIds: string[]
  enabled: boolean
}

export interface PolicyOptions {
  actions: { name: string; scope: string; canAskApproval: boolean }[]
  scopes: { name: string; description: string }[]
}

const path = (id: string) => `/policies/${encodeURIComponent(id)}`

export const listPolicies = (signal?: AbortSignal) => adminGet<PolicyView[]>('/policies', signal)
export const getPolicyOptions = (signal?: AbortSignal) => adminGet<PolicyOptions>('/policies/options', signal)
export const getPolicy = (id: string, signal?: AbortSignal) => adminGet<PolicyView>(path(id), signal)
export const createPolicy = (policy: PolicyDraft) => adminPost<PolicyView>('/policies', policy)
/** 409 policy_changed when somebody else saved a newer version. */
export const changePolicy = (id: string, policy: PolicyDraft & { version: number }) =>
  adminPut<PolicyView>(path(id), policy)
/** Ends it for good; it stays readable in the audit log. */
export const endPolicy = (id: string) => adminDelete(path(id))

export interface Simulation {
  decision: 'allowed' | 'denied' | 'approval_required'
  /** A short fixed word: which rule decided. */
  reasonCode: string
  /** ISO-8601: the moment it is about. */
  at: string
  /** The policy that decided, or null when it was something else. */
  policy: { id: string; name: string } | null
}

/** What AgentPass would decide; nothing happens. */
export const simulate = (question: { agentId: string | null; action: string; at?: string }) =>
  adminPost<Simulation>('/policies/simulate', question)
