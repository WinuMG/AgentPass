import { useCallback } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { goToServerPage } from './navigation.ts'
import { ROUTES, isAppRoute, isSafeNext } from './routes.ts'

/**
 * Where to go after any login step: a page of this app in the router (/account, /mfa), or a server page with a
 * full page load (back to /authorize). Anything that is not a same-site path goes to the account page.
 *
 * A page that sent the user to log in (/login?next=/approve/abc) gets them back when the server has nowhere
 * special to send them; the 2-step page keeps that wish. Only pages of this app count, never another site.
 *
 * The one exception: a login started from the admin console (/login?to=console) may end on another site, the
 * console, whose address only the server knows (from its settings). The 2-step page keeps "to=console" too.
 */
export function useGoNext(): (next: string) => void {
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const wanted = params.get('next')
  const returnTo = wanted !== null && isSafeNext(wanted) && isAppRoute(wanted) ? wanted : undefined
  const fromConsole = params.get('to') === 'console'
  return useCallback(
    (next: string) => {
      if (fromConsole && isHttpUrl(next)) {
        goToServerPage(next)
        return
      }
      let destination = isSafeNext(next) ? next : ROUTES.account
      if (returnTo !== undefined && destination === ROUTES.account) {
        destination = returnTo
      } else if (destination === ROUTES.mfa && (returnTo !== undefined || fromConsole)) {
        const keep = new URLSearchParams()
        if (returnTo !== undefined) {
          keep.set('next', returnTo)
        }
        if (fromConsole) {
          keep.set('to', 'console')
        }
        destination = `${ROUTES.mfa}?${keep.toString()}`
      }
      if (isAppRoute(destination)) {
        navigate(destination, { replace: true })
      } else {
        goToServerPage(destination)
      }
    },
    [navigate, returnTo, fromConsole],
  )
}

function isHttpUrl(value: string): boolean {
  try {
    const url = new URL(value)
    return url.protocol === 'https:' || url.protocol === 'http:'
  } catch {
    return false
  }
}
