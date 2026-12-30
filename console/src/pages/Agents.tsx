import { useState } from 'react'
import { Link } from 'react-router'
import { messageOf } from '../api/client.ts'
import {
  activateAgent,
  deleteAgent,
  listAgents,
  rotateAgentSecret,
  type AgentSecret,
  type AgentView,
} from '../api/agents.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { ConfirmDeleteDialog } from '../components/ConfirmDeleteDialog.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { SuspendDialog } from '../components/SuspendDialog.tsx'
import { useConfirm } from '../lib/useConfirm.tsx'
import { useMay } from '../lib/me.ts'
import { useLatest } from '../lib/useLatest.ts'

const STATUS_TEXT: Record<AgentView['status'], string> = {
  active: 'Active',
  suspended: 'Suspended',
  revoked: 'Revoked',
  expired: 'Expired',
}

/** AI agents: who owns each one, what it may do, which actions are risky, until when (FR-10). */
export default function Agents() {
  const may = useMay()
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [deleting, setDeleting] = useState<AgentView | null>(null)
  const [suspending, setSuspending] = useState<AgentView | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  // A new secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [rotated, setRotated] = useState<AgentSecret | null>(null)
  const [reloads, setReloads] = useState(0)
  const { ask, dialog } = useConfirm()

  const { result: agents, loading } = useLatest(String(reloads), listAgents, (error) =>
    setMessage({ tone: 'error', text: messageOf(error) }),
  )

  async function activate(agent: AgentView) {
    const question = {
      title: `Activate ${agent.name} again?`,
      text: 'It can act for its users again. Tokens and approvals from before stay dead: users log in to it again.',
      yes: 'Activate',
    }
    if (busyId !== null || !(await ask(question))) {
      return
    }
    setBusyId(agent.id)
    setMessage(null)
    try {
      await activateAgent(agent.id)
      setMessage({ tone: 'success', text: `${agent.name} is active again.` })
      setReloads((count) => count + 1)
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setBusyId(null)
    }
  }

  async function rotate(agent: AgentView) {
    const question = {
      title: `Make a new secret for ${agent.name}?`,
      text: 'The old secret stops working at once: the agent must get the new one before it can act again.',
      yes: 'Make a new secret',
      danger: true,
    }
    if (busyId !== null || !(await ask(question))) {
      return
    }
    setBusyId(agent.id)
    setMessage(null)
    try {
      setRotated(await rotateAgentSecret(agent.id))
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setBusyId(null)
    }
  }

  function deleted(agent: AgentView, outcome: 'deleted' | 'gone') {
    setDeleting(null)
    setMessage({
      tone: 'success',
      text: outcome === 'deleted' ? `${agent.name} was deleted.` : `${agent.name} was already deleted.`,
    })
    setReloads((count) => count + 1)
  }

  return (
    <section>
      <header className="page-header with-action">
        <div>
          <h1>Agents</h1>
          <p className="muted">AI agents with an owner, allowed scopes, risky scopes and an end date.</p>
        </div>
        {may('agents:register') && (
          <Link className="button primary" to="/agents/new">
            New agent
          </Link>
        )}
      </header>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      {rotated && (
        <SecretOnce
          label="Agent client"
          id={rotated.agent.clientId}
          secret={rotated.clientSecret}
          onDone={() => {
            setRotated(null)
            setMessage({
              tone: 'success',
              text: `The new secret of ${rotated.agent.name} is active; the old one no longer works.`,
            })
          }}
        />
      )}

      {agents === null && loading && <p className="muted">Loading…</p>}
      {agents !== null && agents.length === 0 && <p className="muted">No agents yet.</p>}
      {agents !== null && agents.length > 0 && !rotated && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Name</th>
                <th scope="col">Status</th>
                <th scope="col">Owner</th>
                <th scope="col">Ends</th>
                <th scope="col">Allowed scopes</th>
                <th scope="col">Risky scopes</th>
                <th scope="col">APIs</th>
                <th scope="col">Client id</th>
                <th scope="col">
                  <span className="visually-hidden">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {agents.map((agent) => (
                <tr key={agent.id}>
                  <th scope="row">{agent.name}</th>
                  <td>
                    <span className={`badge ${agent.status === 'active' ? 'on' : 'off'}`}>
                      {STATUS_TEXT[agent.status]}
                    </span>
                  </td>
                  <td>{agent.ownerEmail ?? <span className="muted">account deleted</span>}</td>
                  <td>
                    <time dateTime={agent.expiresAt}>{new Date(agent.expiresAt).toLocaleDateString()}</time>
                  </td>
                  <td className="wrap">{agent.allowedScopes.join(' ')}</td>
                  <td className="wrap">
                    {agent.riskyScopes.length === 0 ? (
                      <span className="muted">none</span>
                    ) : (
                      agent.riskyScopes.map((scope) => (
                        <span key={scope} className="badge risky">
                          {scope} <span className="badge-note">risky</span>
                        </span>
                      ))
                    )}
                  </td>
                  <td className="wrap">
                    {agent.allowedResources.length === 0 ? (
                      <span className="muted">none (register again to add one)</span>
                    ) : (
                      <ul className="plain-list">
                        {agent.allowedResources.map((resource) => (
                          <li key={resource} className="uri">
                            {resource}
                          </li>
                        ))}
                      </ul>
                    )}
                  </td>
                  <td>
                    <code>{agent.clientId}</code>
                  </td>
                  <td className="row-actions">
                    {may('agents:manage') && (
                      <>
                        {agent.status === 'active' && (
                          <button type="button" className="button" disabled={busyId !== null}
                            aria-label={`Suspend ${agent.name}`} onClick={() => setSuspending(agent)}>
                            Suspend
                          </button>
                        )}
                        {agent.status === 'suspended' && (
                          <button type="button" className="button" disabled={busyId !== null}
                            aria-label={`Activate ${agent.name}`} onClick={() => void activate(agent)}>
                            Activate
                          </button>
                        )}
                        {(agent.status === 'active' || agent.status === 'suspended') && (
                          <button type="button" className="button" disabled={busyId !== null}
                            aria-label={`Rotate secret of ${agent.name}`} onClick={() => void rotate(agent)}>
                            Rotate secret
                          </button>
                        )}
                        <button type="button" className="button danger" disabled={busyId !== null}
                          aria-label={`Delete ${agent.name}`} onClick={() => setDeleting(agent)}>
                          Delete
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {dialog}
      {suspending && (
        <SuspendDialog
          agent={suspending}
          onClose={() => setSuspending(null)}
          onSuspended={() => {
            setMessage({ tone: 'success', text: `${suspending.name} is suspended.` })
            setSuspending(null)
            setReloads((count) => count + 1)
          }}
        />
      )}
      {deleting && (
        <ConfirmDeleteDialog
          title={`Delete ${deleting.name}?`}
          confirmText={deleting.clientId}
          buttonLabel="Delete agent"
          onConfirm={() => deleteAgent(deleting.id)}
          onClose={() => setDeleting(null)}
          onDeleted={(outcome) => deleted(deleting, outcome)}
        >
          <p>
            The agent <code>{deleting.clientId}</code> stops at once, and every permission users gave it is deleted.
            This cannot be undone.
          </p>
        </ConfirmDeleteDialog>
      )}
    </section>
  )
}
