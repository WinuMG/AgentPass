// Apps (OAuth clients) in the Admin API (server class lk.agentpass.admin.AdminClientController).
import { adminDelete, adminGet, adminPost, adminPut } from './client.ts'

export type AppType = 'confidential' | 'public'

export interface ClientView {
  id: string
  name: string
  type: AppType
  redirectUris: string[]
  allowedScopes: string[]
  grantTypes: string[]
  /** Always true for a public app. */
  requirePkce: boolean
  /** An AI agent's client: managed on the Agents page, never edited or deleted here. */
  agent: boolean
  /** It registered itself (POST /register): no admin checked who made it. Always needs PKCE. */
  dynamic: boolean
  /** Where that self-registration came from; null for apps an admin added. */
  registeredIp: string | null
  /** ISO-8601 */
  createdAt: string
}

/** The answer to create / rotate. The secret is shown once and must never be stored anywhere. */
export interface Created {
  client: ClientView
  /** Only for a confidential app. */
  clientSecret?: string
}

export interface ScopeOption {
  name: string
  description: string
  /** Means "a person logged in": a program (client_credentials) never gets it. */
  userOnly: boolean
}

export interface Options {
  scopes: ScopeOption[]
  grantTypes: string[]
}

/** What the form sends. Id and type are set once, when the app is created. */
export interface AppInput {
  name: string
  redirectUris: string[]
  allowedScopes: string[]
  grantTypes: string[]
  requirePkce: boolean
}

export interface NewApp extends AppInput {
  id: string
  type: AppType
}

const path = (id: string) => `/clients/${encodeURIComponent(id)}`

export const listClients = (signal?: AbortSignal) => adminGet<ClientView[]>('/clients', signal)
export const getClient = (id: string, signal?: AbortSignal) => adminGet<ClientView>(path(id), signal)
export const getOptions = (signal?: AbortSignal) => adminGet<Options>('/clients/options', signal)
export const createClient = (app: NewApp) => adminPost<Created>('/clients', app)
export const updateClient = (id: string, app: AppInput) => adminPut<ClientView>(path(id), app)
export const rotateSecret = (id: string) => adminPost<Created>(`${path(id)}/secret`)
export const deleteClient = (id: string) => adminDelete(path(id))
