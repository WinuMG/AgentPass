// Accounts in the Admin API (server class lk.agentpass.admin.AdminUserController).
import { adminDelete, adminGet, adminPost, adminPut } from './client.ts'

/** What an account may do in the console; nobody has to have one (server class lk.agentpass.roles.Role). */
export type Role = 'ADMIN' | 'DEVELOPER' | 'AUDITOR'

/** One thing a role allows (server class lk.agentpass.roles.Permission). */
export type Permission =
  | 'console:use'
  | 'agents:read'
  | 'agents:read_any'
  | 'agents:register'
  | 'agents:register_any'
  | 'agents:manage'
  | 'policies:read'
  | 'policies:manage'
  | 'users:read'
  | 'users:manage'
  | 'roles:manage'
  | 'apps:read'
  | 'apps:manage'
  | 'consents:read'
  | 'consents:manage'
  | 'keys:read'
  | 'keys:manage'
  | 'audit:read'

/** The person using the console. The server checks every request again; this only decides what is shown. */
export interface Me {
  id: string
  email: string
  roles: Role[]
  permissions: Permission[]
}

export interface RoleView {
  role: Role
  permissions: Permission[]
}

export interface UserView {
  id: string
  email: string
  emailVerified: boolean
  /** ISO-8601 */
  createdAt: string
  disabled: boolean
  roles: Role[]
  totpEnabled: boolean
  passkeyCount: number
}

export interface Page<T> {
  items: T[]
  page: number
  size: number
  total: number
}

export const PAGE_SIZE = 20

export function getMe(signal?: AbortSignal): Promise<Me> {
  return adminGet('/me', signal)
}

export function searchUsers(search: string, page: number, signal?: AbortSignal): Promise<Page<UserView>> {
  const query = new URLSearchParams({ search, page: String(page), size: String(PAGE_SIZE) })
  return adminGet(`/users?${query.toString()}`, signal)
}

export const listRoles = (signal?: AbortSignal) => adminGet<RoleView[]>('/roles', signal)

const path = (id: string) => `/users/${encodeURIComponent(id)}`

export const disableUser = (id: string) => adminPost(`${path(id)}/disable`)
export const enableUser = (id: string) => adminPost(`${path(id)}/enable`)
export const changeRoles = (id: string, roles: Role[]) => adminPut(`${path(id)}/roles`, { roles })
export const deleteUser = (id: string) => adminDelete(path(id))
export const resetTotp = (id: string) => adminDelete(`${path(id)}/totp`)
