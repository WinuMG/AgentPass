import { useEffect, useRef, useState, type ReactNode, type RefObject } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { decideApproval, getApproval, type Approval } from '../api/approvals.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { Avatar } from '../components/Avatar.tsx'
import { Countdown } from '../components/Countdown.tsx'
import { FocusLayout } from '../components/FocusLayout.tsx'
import {
  CheckCircleIcon,
  ClockIcon,
  CrossCircleIcon,
  FingerprintIcon,
  ShieldCheckIcon,
  Spinner,
} from '../components/icons.tsx'
import { clinicTime } from '../lib/clinicTime.ts'
import { secondsLeftNow, useTick } from '../lib/countdown.ts'
import { PasskeyError, confirmWithPasskey, isPasskeySupported } from '../lib/passkey.ts'
import { ROUTES, approvalPath, loginThen } from '../routes.ts'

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
 *
 * Made for a phone and little time: who asks, how long is left, and what it costs come first; both buttons are always
 * on the screen, and everything else scrolls behind them.
 */
export default function ApproveDetailPage() {
  const { id = '' } = useParams()
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [busy, setBusy] = useState<Busy>()
  const [error, setError] = useState<string>()
  const [noPasskey, setNoPasskey] = useState(false)
  const [done, setDone] = useState<'approved' | 'denied'>()
  const [tries, setTries] = useState(0)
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
          navigate(loginThen(approvalPath(id)), { replace: true })
        } else if (err instanceof ApiError && err.status === 404) {
          setState({ kind: 'gone' })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    return () => {
      active = false
    }
  }, [id, navigate, tries])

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
      navigate(loginThen(approvalPath(id)), { replace: true })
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
  const outcome = done ?? (state.kind === 'ready' && state.approval.status !== 'pending' ? state.approval.status : undefined)

  return (
    <FocusLayout tabTitle="Approve a request" back={{ to: ROUTES.approve, label: 'All requests' }}>
      {state.kind === 'loading' && (
        <>
          <h1 className="visually-hidden">Approve a request</h1>
          <p className="muted" aria-live="polite">
            Loading…
          </p>
        </>
      )}
      {state.kind === 'failed' && (
        <>
          <h1>Approve a request</h1>
          <Alert tone="error">{state.message}</Alert>
          <button
            type="button"
            className="secondary"
            onClick={() => {
              setState({ kind: 'loading' })
              setTries((count) => count + 1)
            }}
          >
            Try again
          </button>
        </>
      )}
      {state.kind === 'gone' && (
        <Result icon={<ClockIcon />} title="Too late" alert>
          This request has ended or no longer exists. Nothing was approved.
        </Result>
      )}

      {outcome === 'approved' && (
        <Result icon={<CheckCircleIcon />} title="Approved" tone="ok" titleRef={result}>
          {done === undefined ? 'You approved this.' : `${agentName} can now do this one thing, and only this.`}
        </Result>
      )}
      {outcome === 'denied' && (
        <Result icon={<CrossCircleIcon />} title="Denied" titleRef={result}>
          {done === undefined ? 'You denied this.' : `${agentName} was told no. Nothing happens.`}
        </Result>
      )}
      {pending && left === 0 && (
        <Result icon={<ClockIcon />} title="Too late" alert>
          This request has ended. {agentName} has to ask again. Nothing was approved.
        </Result>
      )}

      {state.kind === 'ready' && open && (
        <>
          <div className="ask">
            <Avatar name={agentName} />
            <h1>{agentName} asks for your approval</h1>
          </div>
          <Countdown seconds={left} />
          <Asked approval={state.approval} />
          <Details approval={state.approval} />

          <div className="decide">
            {error !== undefined && <Alert tone="error">{error}</Alert>}
            {noPasskey && (
              <Alert tone="error">
                Approving needs a passkey, and your account has none yet.{' '}
                <Link to={ROUTES.account}>Add a passkey</Link>, then come back. You can still deny.
              </Alert>
            )}
            {!isPasskeySupported() && (
              <p className="hint">This browser cannot use passkeys. Open this page on your phone to approve.</p>
            )}
            <p className="decide-note">
              <ShieldCheckIcon />
              Only approve if you asked for this.
            </p>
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
          </div>
        </>
      )}
    </FocusLayout>
  )
}

/** What it is about, in large letters: the amount and who gets it, the doctor and the time, or the agent's own words. */
function Asked({ approval }: { approval: Approval }) {
  const { payment, appointment, bindingMessage } = approval
  if (appointment !== null) {
    const { day, time } = clinicTime(appointment.startsAt)
    return (
      <div className="asked">
        <p className="asked-label">Book</p>
        {/* The exact values the token will carry; the API refuses any other doctor or time. */}
        <p className="booking-doctor">{appointment.doctor}</p>
        <p className="amount">{time}</p>
        <p className="payee">
          on <strong>{day}</strong>
        </p>
      </div>
    )
  }
  if (payment === null) {
    // Plain text on purpose: React escapes it, so the agent's words can never become HTML.
    return <blockquote className="asked words">{bindingMessage}</blockquote>
  }
  return (
    <div className="asked">
      <p className="asked-label">Pay</p>
      {/* The exact values the token will carry; the API refuses any other order, amount or payee. */}
      <p className="amount">
        {payment.currency} {payment.amount.toLocaleString('en-US')}
      </p>
      <p className="payee">
        to <strong>{payment.payee}</strong>
      </p>
    </div>
  )
}

/** Always open: nothing the person agrees to is hidden. */
function Details({ approval }: { approval: Approval }) {
  return (
    <section className="approval-details" aria-labelledby="details-title">
      <h2 id="details-title">Details</h2>
      <dl>
        {approval.payment !== null && (
          <div>
            <dt>Order number</dt>
            <dd>
              <code>{approval.payment.orderId}</code>
            </dd>
          </div>
        )}
        {approval.appointment !== null && (
          <div>
            <dt>Time zone</dt>
            <dd>The clinic's own time (UTC{clinicTime(approval.appointment.startsAt).offset})</dd>
          </div>
        )}
        {(approval.payment !== null || approval.appointment !== null) && (
          <div>
            <dt>In its own words</dt>
            <dd>{approval.bindingMessage}</dd>
          </div>
        )}
        <div>
          <dt>Permission</dt>
          <dd>
            {approval.scopes.map((scope) => (
              <span key={scope.name} className="permission-line">
                {scope.description} <code>{scope.name}</code>
                {scope.risky && <span className="tag">needs your OK</span>}
              </span>
            ))}
          </dd>
        </div>
        <div>
          <dt>Service it uses</dt>
          <dd>{approval.resource}</dd>
        </div>
      </dl>
    </section>
  )
}

interface ResultProps {
  icon: ReactNode
  title: string
  tone?: 'ok'
  /** It ended on its own: a screen reader says so at once. */
  alert?: boolean
  titleRef?: RefObject<HTMLHeadingElement | null>
  children: ReactNode
}

/** The end of a request: approved, denied or too late, and where to go now. */
function Result({ icon, title, tone, alert, titleRef, children }: ResultProps) {
  return (
    <div className={tone === 'ok' ? 'result ok' : 'result'} role={alert ? 'alert' : undefined}>
      {icon}
      <h1 ref={titleRef} tabIndex={-1}>
        {title}
      </h1>
      <p>{children}</p>
      <Link className="button" to={ROUTES.approve}>
        Back to requests
      </Link>
    </div>
  )
}
