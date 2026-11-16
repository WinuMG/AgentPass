import { useCallback } from 'react'
import { useNavigate } from 'react-router'
import { goToServerPage } from './navigation.ts'
import { ROUTES, isAppRoute, isSafeNext } from './routes.ts'

/**
 * Where to go after any login step: a page of this app in the router (/account, /mfa), or a server page with a
 * full page load (back to /authorize). Anything that is not a same-site path goes to the account page.
 */
export function useGoNext(): (next: string) => void {
  const navigate = useNavigate()
  return useCallback(
    (next: string) => {
      const destination = isSafeNext(next) ? next : ROUTES.account
      if (isAppRoute(destination)) {
        navigate(destination, { replace: true })
      } else {
        goToServerPage(destination)
      }
    },
    [navigate],
  )
}
