import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { decideApproval, getApproval, type Approval } from '../api/approvals.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { CheckCircleIcon, FingerprintIcon, Spinner } from '../components/icons.tsx'
import { formatLeft, secondsLeftNow, useTick } from '../lib/countdown.ts'
import { PasskeyError, confirmWithPasskey, isPasskeySupported } from '../lib/passkey.ts'
import { ROUTES, approvalPath } from '../routes.ts'

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; approval: Approval; receivedAt: number }
  | { kind: 'gone' }
  | { kind: 'failed'; message: string }

type Busy = 'approve' | 'deny' | undefined

/**
 * One request from an AI agent (CIBA, FR-13): exactly what it wants to do, and Approve or Deny. Approving asks for
 * the user's passkey every time (the server insists too); denying never does. The agent's words are shown as plain
 * text, never as HTML.
 */
export default function ApproveDetailPage() {
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [busy, setBusy] = useState<Busy>()
  const [error, setError] = useState<string>()
  const [noPasskey, setNoPasskey] = useState(false)
  const [done, setDone] = useState<'approved' | 'denied'>()
  const result = useRef<HTMLHeadingElement>(null)
  const pending = state.kind === 'ready' && state.approval.status === 'pending' && done === undefined
  const now = useTick(pending)
  const left = state.kind === 'ready' ? secondsLeftNow(state.approval.secondsLeft, state.receivedAt, now) : 0
  const open = pending && left > 0

  useEffect(() => {
    let active = true
    getApproval(id)
      .then((approval) => active && setState({ kind: 'ready', approval, receivedAt: Date.now() }))
      .catch((err: unknown) => {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(`${ROUTES.login}?next=${encodeURIComponent(approvalPath(id))}`, { replace: true })
        } else if (err instanceof ApiError && err.status === 404) {
          setState({ kind: 'gone' })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    return () => {
      active = false
    }
  }, [id, navigate])

  useEffect(() => {
    if (done !== undefined) {
      result.current?.focus()
    }
  }, [done])

  async function decide(decision: 'approve' | 'deny') {
    setError(undefined)
    setBusy(decision)
    try {
      if (decision === 'approve') {
        await confirmWithPasskey()
      }
      const answer = await decideApproval(id, decision)
      setDone(answer.status === 'approved' ? 'approved' : 'denied')
    } catch (err) {
      handle(err)
    } finally {
      setBusy(undefined)
    }
  }

  function handle(err: unknown) {
    if (err instanceof PasskeyError) {
      if (!err.cancelled) {
        setError(err.message)
      }
      return
    }
    if (!(err instanceof ApiError)) {
      setError(messageOf(err))
      return
    }
    if (err.status === 401) {
      navigate(`${ROUTES.login}?next=${encodeURIComponent(approvalPath(id))}`, { replace: true })
    } else if (err.code === 'no_passkey') {
      setNoPasskey(true)
    } else if (err.status === 404 || err.code === 'no_longer_valid') {
      setState({ kind: 'gone' })
    } else if (err.code === 'already_decided') {
      // Decided in another tab or on another device: show what it is now.
      void getApproval(id)
        .then((approval) => setState({ kind: 'ready', approval, receivedAt: Date.now() }))
        .catch(() => setState({ kind: 'gone' }))
    } else {
      setError(err.message)
    }
  }

  const agentName = state.kind === 'ready' ? state.approval.agentName : 'The agent'

  return (
    <AuthLayout title="Approve a request" subtitle="An AI agent wants to do something for you.">
      <p>
        <Link to={ROUTES.approve}>← All requests</Link>
      </p>

      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'gone' && (
        <Alert tone="error">This request has ended or no longer exists. Nothing was approved.</Alert>
      )}

      {done !== undefined && (
        <div className="approval-done">
          <CheckCircleIcon />
          <h2 ref={result} tabIndex={-1}>
            {done === 'approved' ? 'Approved' : 'Denied'}
          </h2>
          <p>
            {done === 'approved'
              ? `${agentName} can now do this one thing, and only this.`
              : `${agentName} was told no. Nothing happens.`}
          </p>
          <Link to={ROUTES.approve}>Back to requests</Link>
        </div>
      )}

      {state.kind === 'ready' && done === undefined && (
        <>
          <p className="approval-lead">
            <strong>{state.approval.agentName}</strong> (acting for you) asks:
          </p>
          {/* Plain text on purpose: React escapes it, so the agent's words can never become HTML. */}
          <blockquote className="binding-message">{state.approval.bindingMessage}</blockquote>

          <dl className="approval-facts">
            {state.approval.payment !== null && (
              <>
                <dt>Payment</dt>
                <dd className="payment">
                  {/* The exact values the token will carry; the API refuses any other order, amount or payee. */}
                  {state.approval.payment.currency} {state.approval.payment.amount.toLocaleString('en-US')} to{' '}
                  {state.approval.payment.payee}, order <code>{state.approval.payment.orderId}</code>
                </dd>
              </>
            )}
            <dt>Permission</dt>
            <dd>
              <ul className="plain">
                {state.approval.scopes.map((scope) => (
                  <li key={scope.name}>
                    <code>{scope.name}</code>: {scope.description}
                    {scope.risky && <span className="risky-tag">needs your OK</span>}
                  </li>
                ))}
              </ul>
            </dd>
            <dt>For</dt>
            <dd className="resource">{state.approval.resource}</dd>
            <dt>Time left</dt>
            <dd className={left <= 30 && open ? 'time-left soon' : 'time-left'}>
              {state.approval.status !== 'pending' ? '—' : left > 0 ? formatLeft(left) : 'Ended'}
            </dd>
          </dl>

          {state.approval.status === 'approved' && <Alert tone="success">You approved this.</Alert>}
          {state.approval.status === 'denied' && <Alert tone="success">You denied this.</Alert>}
          {pending && left === 0 && (
            <Alert tone="error">This request has ended. {agentName} has to ask again.</Alert>
          )}
          {error !== undefined && <Alert tone="error">{error}</Alert>}
          {noPasskey && (
            <Alert tone="error">
              Approving needs a passkey, and your account has none yet.{' '}
              <Link to={ROUTES.account}>Add a passkey</Link>, then come back. You can still deny.
            </Alert>
          )}

          {open && (
            <div className="actions approval-actions">
              <button
                type="button"
                onClick={() => void decide('approve')}
                disabled={busy !== undefined || noPasskey || !isPasskeySupported()}
              >
                {busy === 'approve' ? <Spinner /> : <FingerprintIcon />}
                {busy === 'approve' ? 'Confirming…' : 'Approve with passkey'}
              </button>
              <button
                type="button"
                className="secondary"
                onClick={() => void decide('deny')}
                disabled={busy !== undefined}
              >
                {busy === 'deny' ? 'Denying…' : 'Deny'}
              </button>
              {!isPasskeySupported() && (
                <p className="hint">This browser cannot use passkeys. Open this page on your phone to approve.</p>
              )}
              <p className="hint">
                Only approve if you asked {state.approval.agentName} for this. If you did not, tap Deny.
              </p>
            </div>
          )}
        </>
      )}
    </AuthLayout>
  )
}
