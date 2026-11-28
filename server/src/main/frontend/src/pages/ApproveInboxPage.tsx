import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { listApprovals, type Approval } from '../api/approvals.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { formatLeft, secondsLeftNow, useTick } from '../lib/countdown.ts'
import { ROUTES, approvalPath } from '../routes.ts'

/** How often the list is asked for again while the page is open and visible. */
export const REFRESH_MS = 5000

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; approvals: Approval[]; receivedAt: number; refreshError?: string }
  | { kind: 'failed'; message: string }

/**
 * Approvals (CIBA, FR-13): the requests from AI agents waiting for the user's OK, on a phone-sized page. It asks
 * again 5 seconds after each answer (never two requests at once), waits while the tab is hidden, and asks at once
 * when the user comes back.
 */
export default function ApproveInboxPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const now = useTick(state.kind === 'ready' && state.approvals.length > 0)

  useEffect(() => {
    let active = true
    let timer: number | undefined
    let waitingForTab = false

    const schedule = () => {
      timer = window.setTimeout(() => {
        if (document.visibilityState === 'hidden') {
          waitingForTab = true
        } else {
          void load()
        }
      }, REFRESH_MS)
    }

    async function load() {
      try {
        const approvals = await listApprovals()
        if (active) {
          setState({ kind: 'ready', approvals, receivedAt: Date.now() })
        }
      } catch (err) {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(`${ROUTES.login}?next=${encodeURIComponent(ROUTES.approve)}`, { replace: true })
          return
        }
        // A failed refresh keeps the list on screen; only a failed first load replaces it.
        setState((current) =>
          current.kind === 'ready'
            ? { ...current, refreshError: messageOf(err) }
            : { kind: 'failed', message: messageOf(err) },
        )
      }
      if (active) {
        schedule()
      }
    }

    const onVisibility = () => {
      if (waitingForTab && document.visibilityState === 'visible') {
        waitingForTab = false
        void load()
      }
    }

    document.addEventListener('visibilitychange', onVisibility)
    void load()
    return () => {
      active = false
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', onVisibility)
    }
  }, [navigate])

  return (
    <AuthLayout title="Approvals" subtitle="Requests from your AI agents that need your OK.">
      <p>
        <Link to={ROUTES.account}>← Your account</Link>
      </p>
      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'ready' && state.refreshError !== undefined && (
        <Alert tone="error">{state.refreshError}</Alert>
      )}
      {state.kind === 'ready' && (
        <p className="muted" aria-live="polite">
          {state.approvals.length === 0
            ? 'Nothing is waiting for your approval.'
            : state.approvals.length === 1
              ? '1 request is waiting for you.'
              : `${state.approvals.length} requests are waiting for you.`}
        </p>
      )}
      {state.kind === 'ready' && state.approvals.length > 0 && (
        <ul className="approval-list">
          {state.approvals.map((approval) => {
            const left = secondsLeftNow(approval.secondsLeft, state.receivedAt, now)
            return (
              <li key={approval.id}>
                <Link
                  className="approval-item"
                  to={approvalPath(approval.id)}
                  aria-label={`${approval.agentName} asks: ${approval.bindingMessage}`}
                >
                  <span className="approval-agent">{approval.agentName} asks:</span>
                  <span className="approval-message">{approval.bindingMessage}</span>
                  <span className="approval-meta">
                    <span>{approval.scopes.filter((scope) => scope.risky).map((scope) => scope.description)
                      .join(', ')}</span>
                    <span className={left <= 30 ? 'time-left soon' : 'time-left'}>
                      {left > 0 ? formatLeft(left) : 'Ended'}
                    </span>
                  </span>
                </Link>
              </li>
            )
          })}
        </ul>
      )}
      {state.kind === 'ready' && (
        <p className="hint">This page checks for new requests every few seconds.</p>
      )}
    </AuthLayout>
  )
}
