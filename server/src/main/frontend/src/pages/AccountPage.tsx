import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router'
import { getAccount, logout, type Account } from '../api/auth.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { ROUTES } from '../routes.ts'

type State = { kind: 'loading' } | { kind: 'ready'; account: Account } | { kind: 'failed'; message: string }

const loginTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

export default function AccountPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [loggingOut, setLoggingOut] = useState(false)

  useEffect(() => {
    let active = true
    getAccount()
      .then((account) => active && setState({ kind: 'ready', account }))
      .catch((err: unknown) => {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(ROUTES.login, { replace: true })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    // React runs effects twice in development (StrictMode); ignore the answer of the first run.
    return () => {
      active = false
    }
  }, [navigate])

  async function handleLogout() {
    setLoggingOut(true)
    try {
      await logout()
      navigate(`${ROUTES.login}?logout`, { replace: true })
    } catch (err) {
      setState({ kind: 'failed', message: messageOf(err) })
      setLoggingOut(false)
    }
  }

  return (
    <AuthLayout title="Your account">
      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'ready' && (
        <>
          <p>
            Logged in as <strong>{state.account.email}</strong>
          </p>
          <p className="muted">Since {loginTime.format(new Date(state.account.authTime))}</p>
        </>
      )}
      <button type="button" className="secondary" onClick={handleLogout} disabled={loggingOut}>
        {loggingOut ? 'Logging out…' : 'Log out'}
      </button>
    </AuthLayout>
  )
}
