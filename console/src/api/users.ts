// Accounts in the Admin API (server class lk.agentpass.admin.AdminUserController).
import { adminDelete, adminGet, adminPost } from './client.ts'

export interface UserView {
  id: string
  email: string
  emailVerified: boolean
  /** ISO-8601 */
  createdAt: string
  disabled: boolean
  admin: boolean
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

export function getMe(signal?: AbortSignal): Promise<UserView> {
  return adminGet('/me', signal)
}

export function searchUsers(search: string, page: number, signal?: AbortSignal): Promise<Page<UserView>> {
  const query = new URLSearchParams({ search, page: String(page), size: String(PAGE_SIZE) })
  return adminGet(`/users?${query.toString()}`, signal)
}

const path = (id: string) => `/users/${encodeURIComponent(id)}`

export const disableUser = (id: string) => adminPost(`${path(id)}/disable`)
export const enableUser = (id: string) => adminPost(`${path(id)}/enable`)
export const deleteUser = (id: string) => adminDelete(path(id))
export const resetTotp = (id: string) => adminDelete(`${path(id)}/totp`)
