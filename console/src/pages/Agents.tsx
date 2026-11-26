import { useEffect, useState } from 'react'
import { Link } from 'react-router'
import { messageOf } from '../api/client.ts'
import { activateAgent, deleteAgent, listAgents, suspendAgent, type AgentView } from '../api/agents.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { ConfirmDeleteDialog } from '../components/ConfirmDeleteDialog.tsx'

const STATUS_TEXT: Record<AgentView['status'], string> = {
  active: 'Active',
  suspended: 'Suspended',
  revoked: 'Revoked',
  expired: 'Expired',
}

/** AI agents: who owns each one, what it may do, which actions are risky, until when (FR-10). */
export default function Agents() {
  const [agents, setAgents] = useState<AgentView[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [deleting, setDeleting] = useState<AgentView | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [reloads, setReloads] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    listAgents(controller.signal)
      .then((found) => {
        if (!controller.signal.aborted) {
          setAgents(found)
          setFailed(false)
        }
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setFailed(true)
          setMessage({ tone: 'error', text: messageOf(error) })
        }
      })
    return () => controller.abort()
  }, [reloads])

  async function change(agent: AgentView, action: 'suspend' | 'activate') {
    const question =
      action === 'suspend'
        ? `Suspend ${agent.name}? It stops at once: no new tokens, and the tokens it has stop working.`
        : `Activate ${agent.name} again?`
    if (busyId !== null || !window.confirm(question)) {
      return
    }
    setBusyId(agent.id)
    setMessage(null)
    try {
      await (action === 'suspend' ? suspendAgent(agent.id) : activateAgent(agent.id))
      setMessage({
        tone: 'success',
        text: action === 'suspend' ? `${agent.name} is suspended.` : `${agent.name} is active again.`,
      })
      setReloads((count) => count + 1)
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
        <Link className="button primary" to="/agents/new">
          New agent
        </Link>
      </header>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      {agents === null && !failed && <p className="muted">Loading…</p>}
      {agents !== null && agents.length === 0 && <p className="muted">No agents yet.</p>}
      {agents !== null && agents.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Name</th>
                <th scope="col">Client id</th>
                <th scope="col">Owner</th>
                <th scope="col">Allowed scopes</th>
                <th scope="col">Risky scopes</th>
                <th scope="col">APIs</th>
                <th scope="col">Ends</th>
                <th scope="col">Status</th>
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
                    <code>{agent.clientId}</code>
                  </td>
                  <td>{agent.ownerEmail ?? <span className="muted">account deleted</span>}</td>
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
                    <time dateTime={agent.expiresAt}>{new Date(agent.expiresAt).toLocaleDateString()}</time>
                  </td>
                  <td>
                    <span className={`badge ${agent.status === 'active' ? 'on' : 'off'}`}>
                      {STATUS_TEXT[agent.status]}
                    </span>
                  </td>
                  <td className="row-actions">
                    {agent.status === 'active' && (
                      <button type="button" className="button" disabled={busyId !== null}
                        aria-label={`Suspend ${agent.name}`} onClick={() => void change(agent, 'suspend')}>
                        Suspend
                      </button>
                    )}
                    {agent.status === 'suspended' && (
                      <button type="button" className="button" disabled={busyId !== null}
                        aria-label={`Activate ${agent.name}`} onClick={() => void change(agent, 'activate')}>
                        Activate
                      </button>
                    )}
                    <button type="button" className="button danger" disabled={busyId !== null}
                      aria-label={`Delete ${agent.name}`} onClick={() => setDeleting(agent)}>
                      Delete
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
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
