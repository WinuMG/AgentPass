// Page routes handled by React Router. Keep in sync with SpaPages.ROUTES on the server, which answers these
// paths with index.html and opens them in SecurityConfig.
import { matchPath } from 'react-router'

export const ROUTES = {
  login: '/login',
  signup: '/signup',
  account: '/account',
  totpSetup: '/account/totp',
  connectedAgents: '/account/agents',
  mfa: '/mfa',
  consent: '/consent',
  oauthError: '/oauth/error',
  approve: '/approve',
  approveDetail: '/approve/:id',
} as const

/** The link to one approval request. */
export const approvalPath = (id: string) => `${ROUTES.approve}/${encodeURIComponent(id)}`

/** The login page, which brings the person back to this page of the app afterwards (useGoNext). */
export const loginThen = (page: string) => `${ROUTES.login}?next=${encodeURIComponent(page)}`

const appRoutes = Object.values(ROUTES)

/**
 * Only same-site paths are allowed as a destination ("/account"), never "//evil.com" or "https://evil.com".
 * This stops the login page from being used to send people to another website (open redirect).
 */
export function isSafeNext(next: string): boolean {
  return next.startsWith('/') && !next.startsWith('//') && !next.startsWith('/\\')
}

/** True for pages of this app (patterns like /approve/:id too); other paths (like /authorize) need a full page load. */
export function isAppRoute(path: string): boolean {
  const pathname = new URL(path, window.location.origin).pathname
  return appRoutes.some((route) => matchPath(route, pathname) !== null)
}
