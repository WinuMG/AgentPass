import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { ApiError, messageOf } from '../api/client.ts'
import { getMe, type Me } from '../api/users.ts'
import { LOGIN_URL } from '../lib/agentpass.ts'
import { LogoMark } from './icons.tsx'

type State = { kind: 'loading' } | { kind: 'ready'; me: Me } | { kind: 'blocked'; error: unknown }

/** Shows the console only to someone with a console role and a strong login; otherwise says what to do. */
export function AdminGate({ children }: { children: (me: Me) => ReactNode }) {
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
    return (
      <main className="gate">
        <p className="muted">Loading…</p>
      </main>
    )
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
    text = 'Log in with an account that may use the console, then come back to this tab.'
  } else if (code === 'strong_login_required') {
    title = 'A stronger login is needed'
    text = 'Log in with a passkey or 2-step verification to use the console.'
  } else if (code === 'forbidden') {
    title = 'Your account cannot use the console'
    text = 'Ask an AgentPass admin to give you a role, or log in with another account.'
  } else {
    title = 'The console cannot load'
    text = messageOf(error)
  }

  return (
    <main className="gate">
      <title>AgentPass Console</title>
      <p className="brand">
        <LogoMark />
        <span>AgentPass</span>
      </p>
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
    </main>
  )
}
