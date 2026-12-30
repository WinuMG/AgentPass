import { createContext, useContext } from 'react'
import type { Me, Permission } from '../api/users.ts'

/** Who uses the console: set once by App, after AdminGate has asked the server. */
export const MeContext = createContext<Me | null>(null)

export function useMe(): Me {
  const me = useContext(MeContext)
  if (me === null) {
    throw new Error('useMe is only for pages inside the console')
  }
  return me
}

/** `const may = useMay(); may('agents:manage')`: whether to show something. The server decides again. */
export function useMay(): (permission: Permission) => boolean {
  const { permissions } = useMe()
  return (permission) => permissions.includes(permission)
}
