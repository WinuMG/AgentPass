import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { listConnectedAgents, revokeConnectedAgent, type ConnectedAgent } from '../api/agents.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { ROUTES, loginThen } from '../routes.ts'

type State = { kind: 'loading' } | { kind: 'ready'; agents: ConnectedAgent[] } | { kind: 'failed'; message: string }
type Notice = { tone: 'success' | 'error'; text: string }

const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })
const relative = new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' })

/** "in 5 hours", "in 3 days": how long until the permission ends. */
function timeLeft(until: Date, now: Date = new Date()): string {
  const minutes = Math.max(0, Math.round((until.getTime() - now.getTime()) / 60_000))
  if (minutes < 60) {
    return relative.format(minutes, 'minute')
  }
  const hours = Math.round(minutes / 60)
  return hours < 48 ? relative.format(hours, 'hour') : relative.format(Math.round(hours / 24), 'day')
}

/** Connected agents (FR-11): which AI agents may act for the user now, and stopping one at any moment. */
export default function ConnectedAgentsPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [notice, setNotice] = useState<Notice>()

  useEffect(() => {
    let active = true
    listConnectedAgents()
      .then((agents) => active && setState({ kind: 'ready', agents }))
      .catch((err: unknown) => {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(loginThen(ROUTES.connectedAgents), { replace: true })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    // React runs effects twice in development (StrictMode); ignore the answer of the first run.
    return () => {
      active = false
    }
  }, [navigate])

  async function revoke(agent: ConnectedAgent) {
    setNotice(undefined)
    try {
      await revokeConnectedAgent(agent.consentId)
    } catch (err) {
      // 404: it already ended (another tab, an admin, or it expired); the result is the same for the user.
      if (!(err instanceof ApiError && err.status === 404)) {
        setNotice({ tone: 'error', text: messageOf(err) })
        return
      }
    }
    setState((current) =>
      current.kind === 'ready'
        ? { kind: 'ready', agents: current.agents.filter((item) => item.consentId !== agent.consentId) }
        : current,
    )
    setNotice({ tone: 'success', text: `${agent.agentName} can no longer act for you.` })
  }

  return (
    <AuthLayout title="Connected agents" subtitle="AI agents that can act for you right now.">
      <p>
        <Link to={ROUTES.account}>← Your account</Link>
      </p>
      {notice !== undefined && <Alert tone={notice.tone}>{notice.text}</Alert>}
      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'ready' && state.agents.length === 0 && (
        <p className="muted">No AI agents can act for you. When you allow one, it shows up here.</p>
      )}
      {state.kind === 'ready' && state.agents.length > 0 && (
        <ul className="agent-cards">
          {state.agents.map((agent) => (
            <AgentCard key={agent.consentId} agent={agent} onRevoke={() => revoke(agent)} />
          ))}
        </ul>
      )}
    </AuthLayout>
  )
}

function AgentCard({ agent, onRevoke }: { agent: ConnectedAgent; onRevoke: () => Promise<void> }) {
  const [confirming, setConfirming] = useState(false)
  const [busy, setBusy] = useState(false)
  const revokeButton = useRef<HTMLButtonElement>(null)
  const keepButton = useRef<HTMLButtonElement>(null)
  const headingId = `agent-${agent.consentId}`
  const until = new Date(agent.expiresAt)

  const wasConfirming = useRef(false)

  useEffect(() => {
    if (confirming) {
      // The safe choice gets the focus: Enter keeps the agent, it never removes it by accident.
      keepButton.current?.focus()
    } else if (wasConfirming.current) {
      // Back to where the user was, once the button is on screen again.
      revokeButton.current?.focus()
    }
    wasConfirming.current = confirming
  }, [confirming])

  function cancel() {
    setConfirming(false)
  }

  function escape(event: KeyboardEvent<HTMLButtonElement>) {
    if (event.key === 'Escape') {
      cancel()
    }
  }

  async function confirm() {
    setBusy(true)
    await onRevoke()
    setBusy(false)
  }

  return (
    <li className="agent-card" aria-labelledby={headingId}>
      <h2 id={headingId}>{agent.agentName}</h2>
      {agent.ownerEmail && <p className="muted">Owned by {agent.ownerEmail}</p>}
      {!agent.agentActive && (
        <p className="paused" role="note">
          Paused by an administrator: it cannot act for you until it is turned back on.
        </p>
      )}
      <p className="label">Can:</p>
      <ul className="scopes">
        {agent.scopes.map((scope) => (
          <li key={scope.name}>{scope.description}</li>
        ))}
      </ul>
      {agent.riskyScopes.length > 0 && (
        <>
          <p className="label">Will always ask you before:</p>
          <ul className="scopes">
            {agent.riskyScopes.map((scope) => (
              <li key={scope.name}>{scope.description}</li>
            ))}
          </ul>
        </>
      )}
      <p className="muted when">
        Until <time dateTime={agent.expiresAt}>{dateTime.format(until)}</time> ({timeLeft(until)})
        <br />
        Allowed on <time dateTime={agent.grantedAt}>{dateTime.format(new Date(agent.grantedAt))}</time>
      </p>
      {confirming ? (
        <fieldset className="confirm">
          <legend>Revoke {agent.agentName}?</legend>
          <p>
            <strong>{agent.agentName}</strong> stops at once and must ask you again before it can act for you.
          </p>
          <div className="actions">
            <button type="button" className="danger" onClick={() => void confirm()} onKeyDown={escape}
              disabled={busy}>
              {busy ? 'Revoking…' : `Revoke ${agent.agentName}`}
            </button>
            <button type="button" className="secondary" ref={keepButton} onClick={cancel} onKeyDown={escape}
              disabled={busy}>
              Keep
            </button>
          </div>
        </fieldset>
      ) : (
        <button
          type="button"
          className="secondary"
          ref={revokeButton}
          onClick={() => setConfirming(true)}
          aria-label={`Revoke ${agent.agentName}…`}
        >
          Revoke…
        </button>
      )}
    </li>
  )
}
