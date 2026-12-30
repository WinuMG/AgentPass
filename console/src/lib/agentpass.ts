// Pages of AgentPass that the console links to. The console has no login form of its own: the admin logs in on the
// AgentPass login page (password + 2-step, or a passkey) and the session cookie does the rest. Only fixed addresses
// from the build are used, never one taken from the address bar, so the console cannot be used as an open redirect.
const LOGIN = import.meta.env.VITE_AGENTPASS_LOGIN_URL ?? '/login'

function page(change: (url: URL) => void): string {
  const url = new URL(LOGIN, window.location.origin)
  change(url)
  return LOGIN.startsWith('/') ? `${url.pathname}${url.search}` : url.toString()
}

/**
 * "to=console" asks AgentPass to send an admin back here after the login (in the same tab); AgentPass takes the
 * console's address from its own settings, not from this link.
 */
export const LOGIN_URL = page((url) => url.searchParams.set('to', 'console'))

/** The login page, which says "You have been logged out". */
export const LOGGED_OUT_URL = page((url) => {
  url.searchParams.set('logout', '')
  url.searchParams.set('to', 'console')
})

/** The admin's own account. In the console's container nginx sends /account on, as it does with /login. */
export const ACCOUNT_URL = page((url) => {
  url.pathname = url.pathname.replace(/\/login$/, '/account')
})
