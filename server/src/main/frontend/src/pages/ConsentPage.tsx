import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import {
  decideConsent,
  getConsent,
  type AgentConsent,
  type AppConsent,
  type ConsentDecision,
  type ConsentRequest,
} from '../api/consent.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { goToServerPage } from '../navigation.ts'
import { ROUTES } from '../routes.ts'

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; consent: ConsentRequest; error?: string }
  | { kind: 'failed'; message: string }

const DURATION_LABELS: Record<string, string> = { '1h': '1 hour', '1d': '1 day', '7d': '7 days' }

export const COULD_NOT_SAVE = 'Your answer could not be saved. Please try again.'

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

  async function decide(consent: ConsentRequest, decision: ConsentDecision, duration?: string) {
    setSending(decision)
    try {
      const { redirect } = await decideConsent(consent.requestId, decision, duration)
      // Back to the app or agent (its registered redirect_uri), which is another website.
      goToServerPage(redirect)
    } catch (err) {
      if (err instanceof ApiError && err.code === 'no_pending_request') {
        // Nothing left to answer: no buttons, only how to start again.
        setState({ kind: 'failed', message: messageOf(err) })
        return
      }
      // A refusal says why (e.g. choose a duration); anything else could not be saved and may simply be tried
      // again: the server keeps the request when saving fails.
      const message = err instanceof ApiError && err.status < 500 ? messageOf(err) : COULD_NOT_SAVE
      setState({ kind: 'ready', consent, error: message })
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
  return consent.kind === 'agent' ? (
    <AgentConsentView consent={consent} error={error} sending={sending} onDecide={decide} />
  ) : (
    <AppConsentView consent={consent} error={error} sending={sending} onDecide={decide} />
  )
}

interface ViewProps<T extends ConsentRequest> {
  consent: T
  error?: string
  sending?: ConsentDecision
  onDecide: (consent: T, decision: ConsentDecision, duration?: string) => void
}

function AppConsentView({ consent, error, sending, onDecide }: ViewProps<AppConsent>) {
  return (
    <AuthLayout title={`Allow ${consent.clientName}?`}>
      {error !== undefined && <Alert tone="error">{error}</Alert>}
      {consent.dynamic && (
        <div className="unverified" role="note">
          <h2>This app registered itself</h2>
          <p>
            AgentPass has not checked who made it, so the name above proves nothing. Allow it only if you just started
            signing in to it yourself.
            {consent.returnHost && (
              <>
                {' '}
                After this you go back to <code>{consent.returnHost}</code>.
              </>
            )}
          </p>
        </div>
      )}
      <p>
        <strong>{consent.clientName}</strong> wants to
        {consent.resource && (
          <>
            {' '}
            use <strong>{consent.resourceName ?? consent.resource}</strong> (<code>{consent.resource}</code>) to
          </>
        )}
        :
      </p>
      <ul className="scopes">
        {consent.scopes.map((scope) => (
          <li key={scope.name}>{scope.description}</li>
        ))}
      </ul>
      <Buttons sending={sending} onAllow={() => onDecide(consent, 'allow')} onDeny={() => onDecide(consent, 'deny')} />
    </AuthLayout>
  )
}

/** "Allow MediBot to act for you?": what it may do, what it will always ask about, and for how long. */
function AgentConsentView({ consent, error, sending, onDecide }: ViewProps<AgentConsent>) {
  // The shortest choice is the default: the user has to choose a longer one on purpose.
  const [duration, setDuration] = useState(consent.durations[0] ?? '1h')

  return (
    <AuthLayout title={`Allow ${consent.agentName} to act for you?`}>
      {error !== undefined && <Alert tone="error">{error}</Alert>}
      <p>
        <strong>{consent.agentName}</strong> is an AI agent
        {consent.ownerEmail && (
          <>
            {' '}
            owned by <strong>{consent.ownerEmail}</strong>
          </>
        )}
        . It wants to do these things for you:
      </p>
      <ul className="scopes">
        {consent.scopes.map((scope) => (
          <li key={scope.name}>{scope.description}</li>
        ))}
      </ul>
      {consent.riskyScopes.length > 0 && (
        <section aria-labelledby="risky-title" className="risky">
          <h2 id="risky-title">{consent.agentName} will ask you each time before it can:</h2>
          <ul className="scopes">
            {consent.riskyScopes.map((scope) => (
              <li key={scope.name}>{scope.description}</li>
            ))}
          </ul>
        </section>
      )}
      <fieldset className="durations">
        <legend>For how long?</legend>
        {consent.durations.map((choice) => (
          <label key={choice} className="choice">
            <input
              type="radio"
              name="duration"
              value={choice}
              checked={duration === choice}
              onChange={() => setDuration(choice)}
            />
            <span>{DURATION_LABELS[choice] ?? choice}</span>
          </label>
        ))}
      </fieldset>
      <Buttons
        sending={sending}
        onAllow={() => onDecide(consent, 'allow', duration)}
        onDeny={() => onDecide(consent, 'deny')}
      />
    </AuthLayout>
  )
}

function Buttons({ sending, onAllow, onDeny }: { sending?: ConsentDecision; onAllow: () => void; onDeny: () => void }) {
  return (
    <div className="actions">
      <button type="button" onClick={onAllow} disabled={sending !== undefined}>
        {sending === 'allow' ? 'Allowing…' : 'Allow'}
      </button>
      <button type="button" className="secondary" onClick={onDeny} disabled={sending !== undefined}>
        {sending === 'deny' ? 'Denying…' : 'Deny'}
      </button>
    </div>
  )
}
