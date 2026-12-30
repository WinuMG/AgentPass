// The roles and their permissions in plain words.
import type { Permission, Role } from '../api/users.ts'

export const ROLE_TEXT: Record<Role, { name: string; text: string }> = {
  ADMIN: { name: 'Administrator', text: 'May see and change everything.' },
  DEVELOPER: { name: 'Developer', text: 'Registers agents of their own, and sees only those.' },
  AUDITOR: { name: 'Auditor', text: 'Sees everything, changes nothing.' },
}
export const ROLES = Object.keys(ROLE_TEXT) as Role[]

export const PERMISSION_TEXT: Record<Permission, string> = {
  'console:use': 'Open the console',
  'agents:read': 'See their own agents',
  'agents:read_any': 'See every agent',
  'agents:register': 'Register agents of their own',
  'agents:register_any': 'Register agents for other people',
  'agents:manage': 'Suspend, activate and delete agents',
  'policies:read': 'See policies and try them out',
  'policies:manage': 'Change policies and limits',
  'users:read': 'See the accounts',
  'users:manage': 'Disable, enable and delete accounts',
  'roles:manage': 'Give and take roles',
  'apps:read': 'See the apps',
  'apps:manage': 'Add, change and delete apps',
  'consents:read': 'See what people allowed agents',
  'consents:manage': 'Take back what people allowed agents',
  'keys:read': 'See the signing keys',
  'keys:manage': 'Change the signing keys',
  'audit:read': 'Read the audit log',
}
