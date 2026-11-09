import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import { decideConsent, getConsent, type ConsentDecision, type ConsentRequest } from '../api/consent.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { goToServerPage } from '../navigation.ts'
import { ROUTES } from '../routes.ts'

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; consent: ConsentRequest; error?: string }
  | { kind: 'failed'; message: string }

export default function ConsentPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [sending, setSending] = useState<ConsentDecision>()

  useEffect(() => {
    let active = true
    getConsent()
      .then((consent) => active && setState({ kind: 'ready', consent }))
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

  async function decide(consent: ConsentRequest, decision: ConsentDecision) {
    setSending(decision)
    try {
      const { redirect } = await decideConsent(consent.requestId, decision)
      // Back to the app (its registered redirect_uri), which is another website.
      goToServerPage(redirect)
    } catch (err) {
      setState({ kind: 'ready', consent, error: messageOf(err) })
      setSending(undefined)
    }
  }

  if (state.kind !== 'ready') {
    return (
      <AuthLayout title="Allow access?">
        {state.kind === 'loading' ? (
          <p className="muted" aria-live="polite">
            Loading…
          </p>
        ) : (
          <Alert tone="error">{state.message}</Alert>
        )}
      </AuthLayout>
    )
  }

  const { consent, error } = state
  return (
    <AuthLayout title={`Allow ${consent.clientName}?`}>
      {error !== undefined && <Alert tone="error">{error}</Alert>}
      <p>
        <strong>{consent.clientName}</strong> wants to:
      </p>
      <ul className="scopes">
        {consent.scopes.map((scope) => (
          <li key={scope.name}>{scope.description}</li>
        ))}
      </ul>
      <div className="actions">
        <button type="button" onClick={() => decide(consent, 'allow')} disabled={sending !== undefined}>
          {sending === 'allow' ? 'Allowing…' : 'Allow'}
        </button>
        <button
          type="button"
          className="secondary"
          onClick={() => decide(consent, 'deny')}
          disabled={sending !== undefined}
        >
          {sending === 'deny' ? 'Denying…' : 'Deny'}
        </button>
      </div>
    </AuthLayout>
  )
}
