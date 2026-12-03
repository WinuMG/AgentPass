import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { ApiError, messageOf } from '../api/client.ts'
import { getMe, type UserView } from '../api/users.ts'

// The console has no login form of its own: the admin logs in on the AgentPass login page (password + 2-step, or
// a passkey) and the session cookie does the rest. Only a fixed URL is linked, never one taken from the address bar,
// so the console cannot be used as an open redirect. "to=console" asks AgentPass to send an admin back here after
// the login (in the same tab); AgentPass takes the console's address from its own settings, not from this link.
const LOGIN_URL = withConsoleTarget(import.meta.env.VITE_AGENTPASS_LOGIN_URL ?? '/login')

function withConsoleTarget(loginUrl: string): string {
  const url = new URL(loginUrl, window.location.origin)
  url.searchParams.set('to', 'console')
  return loginUrl.startsWith('/') ? `${url.pathname}${url.search}` : url.toString()
}

type State = { kind: 'loading' } | { kind: 'ready'; me: UserView } | { kind: 'blocked'; error: unknown }

/** Shows the console only to a signed-in admin with a strong login; otherwise says what to do. */
export function AdminGate({ children }: { children: (me: UserView) => ReactNode }) {
  const [state, setState] = useState<State>({ kind: 'loading' })

  const check = useCallback((signal?: AbortSignal) => {
    getMe(signal)
      .then((me) => setState({ kind: 'ready', me }))
      .catch((error: unknown) => {
        if (!signal?.aborted) {
          setState({ kind: 'blocked', error })
        }
      })
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    check(controller.signal)
    return () => controller.abort()
  }, [check])

  // After logging in in the other tab, coming back to this one is enough.
  const blocked = state.kind === 'blocked'
  useEffect(() => {
    if (!blocked) {
      return undefined
    }
    const onFocus = () => check()
    window.addEventListener('focus', onFocus)
    return () => window.removeEventListener('focus', onFocus)
  }, [blocked, check])

  if (state.kind === 'loading') {
    return <p className="muted">Loading…</p>
  }
  if (state.kind === 'ready') {
    return children(state.me)
  }
  return <Blocked error={state.error} onRetry={() => check()} />
}

function Blocked({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const code = error instanceof ApiError ? error.code : undefined
  const status = error instanceof ApiError ? error.status : 0

  let title: string
  let text: string
  if (status === 401) {
    title = 'Please log in to AgentPass'
    text = 'Log in with your admin account, then come back to this tab.'
  } else if (code === 'strong_login_required') {
    title = 'A stronger login is needed'
    text = 'Log in with a passkey or 2-step verification to use the console.'
  } else if (code === 'forbidden') {
    title = 'Your account is not an admin'
    text = 'Ask an AgentPass admin to give you access, or log in with another account.'
  } else {
    title = 'The console cannot load'
    text = messageOf(error)
  }

  return (
    <section className="notice" aria-labelledby="gate-title">
      <h1 id="gate-title">{title}</h1>
      <p>{text}</p>
      <div className="actions">
        {(status === 401 || status === 403) && (
          <a className="button primary" href={LOGIN_URL}>
            Open AgentPass login
          </a>
        )}
        <button type="button" className="button" onClick={onRetry}>
          Try again
        </button>
      </div>
    </section>
  )
}
