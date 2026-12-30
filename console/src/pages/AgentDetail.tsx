import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { getAgent, type AgentDetail as Detail } from '../api/agents.ts'
import { AgentStatus, Permissions } from '../components/AgentStatus.tsx'
import { Alert } from '../components/Alert.tsx'
import { Badge } from '../components/Badge.tsx'
import { LimitDialog } from '../components/LimitDialog.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { PolicyStatus } from '../components/PolicyStatus.tsx'
import { useMay } from '../lib/me.ts'
import { POLICY_TYPES, policyText } from '../lib/policies.ts'
import { useAgentActions } from '../lib/useAgentActions.tsx'
import { useLatest } from '../lib/useLatest.ts'
import { messageOf } from '../api/client.ts'

/** Everything about one agent: whether it can act, what it may do, and the rules for it. */
export default function AgentDetail() {
  const { id = '' } = useParams()
  const may = useMay()
  const [reloads, setReloads] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const [gone, setGone] = useState(false)
  const { result: agent } = useLatest(
    `${id} ${reloads}`,
    (signal) => getAgent(id, signal),
    (failure) => setError(messageOf(failure)),
  )
  const reload = () => {
    setError(null)
    setReloads((count) => count + 1)
  }
  const { buttons, dialogs, secret, message } = useAgentActions((_, change) =>
    change === 'deleted' ? setGone(true) : reload(),
  )

  return (
    <section>
      <PageHeader
        title={agent?.name ?? 'Agent'}
        back={{ to: '/agents', label: 'Agents' }}
        action={agent && !gone && may('agents:manage') && <div className="actions">{buttons(agent)}</div>}
      />
      {message && <Alert tone={message.tone}>{message.text}</Alert>}
      {secret}
      {error !== null && (
        <Alert tone="error" onRetry={reload}>
          {error}
        </Alert>
      )}
      {agent === null && error === null && <p className="muted">Loading…</p>}
      {agent !== null && !gone && (
        <>
          <Facts agent={agent} />
          <Limit key={agent.limit.version} agent={agent} onReload={reload} />
          <Rules agent={agent} />
          {may('audit:read') && (
            <p>
              <Link to={`/audit?${new URLSearchParams({ agentId: agent.id }).toString()}`}>
                What this agent did, in the audit log
              </Link>
            </p>
          )}
        </>
      )}
      {dialogs}
    </section>
  )
}

function Facts({ agent }: { agent: Detail }) {
  const day = (value: string) => <time dateTime={value}>{new Date(value).toLocaleDateString()}</time>
  return (
    <div className="card">
      <dl className="facts">
        <dt>Status</dt>
        <dd>
          <AgentStatus status={agent.status} />
        </dd>
        <dt>Owner</dt>
        <dd>{agent.ownerEmail ?? <span className="muted">account deleted</span>}</dd>
        <dt>May do</dt>
        <dd>
          <Permissions allowed={agent.allowedScopes} risky={agent.riskyScopes} />
        </dd>
        <dt>APIs</dt>
        <dd>
          <Uris uris={agent.allowedResources} none="none (register again to add one)" />
        </dd>
        <dt>Redirect URIs</dt>
        <dd>
          <Uris uris={agent.redirectUris} none="none" />
        </dd>
        <dt>Client id</dt>
        <dd>
          <code>{agent.clientId}</code>
        </dd>
        <dt>Registered</dt>
        <dd>{day(agent.createdAt)}</dd>
        <dt>Ends</dt>
        <dd>{day(agent.expiresAt)}</dd>
      </dl>
    </div>
  )
}

/** Plain text on purpose: an address somebody registered is never a link in the console. */
function Uris({ uris, none }: { uris: string[]; none: string }) {
  if (uris.length === 0) {
    return <span className="muted">{none}</span>
  }
  return (
    <ul className="plain-list">
      {uris.map((uri) => (
        <li key={uri} className="uri">
          {uri}
        </li>
      ))}
    </ul>
  )
}

/** How often it may call, and how much of this minute is used. */
function Limit({ agent, onReload }: { agent: Detail; onReload: () => void }) {
  const may = useMay()
  const [changing, setChanging] = useState(false)
  const { enabled, perMinute, used, resetsAt } = agent.limit
  const calls = (count: number) => `${count} ${count === 1 ? 'call' : 'calls'}`
  return (
    <>
      <h2>Limit</h2>
      <div className="card">
        <dl className="facts">
          <dt>Allowed</dt>
          <dd>{enabled ? `${calls(perMinute)} a minute` : 'No limit'}</dd>
          <dt>Used now</dt>
          <dd>
            {enabled ? `${Math.min(used, perMinute)} of ${perMinute}` : calls(used)}
            {enabled && used >= perMinute && (
              <>
                {' '}
                <Badge tone="warn">Limit reached</Badge>
              </>
            )}
          </dd>
          <dt>Starts again</dt>
          <dd>
            {resetsAt === null ? (
              <span className="muted">with the next call</span>
            ) : (
              <time dateTime={resetsAt}>{new Date(resetsAt).toLocaleTimeString()}</time>
            )}
          </dd>
        </dl>
        <div className="actions">
          {may('policies:manage') && (
            <button type="button" className="button" onClick={() => setChanging(true)}>
              Change limit
            </button>
          )}
          <button type="button" className="button" onClick={onReload}>
            Refresh
          </button>
        </div>
      </div>
      {changing && <LimitDialog agent={agent} onClose={() => setChanging(false)} onChanged={onReload} />}
    </>
  )
}

function Rules({ agent }: { agent: Detail }) {
  const may = useMay()
  return (
    <>
      <h2>Policies</h2>
      {agent.policies.length === 0 ? (
        <p className="muted">No policy. The agent may do what it was registered for and its users allowed.</p>
      ) : (
        <ul className="rules card">
          {agent.policies.map((policy) => (
            <li key={policy.id}>
              <div>
                {may('policies:manage') ? (
                  <Link className="row-link" to={`/policies/${policy.id}`}>
                    {policy.name}
                  </Link>
                ) : (
                  <strong>{policy.name}</strong>
                )}
                <span className="second-line">
                  {POLICY_TYPES[policy.type].name}
                  {policy.appliesToAll && ', for every agent'}
                </span>
                <p>{policyText(policy)}</p>
              </div>
              <PolicyStatus policy={policy} />
            </li>
          ))}
        </ul>
      )}
      {may('policies:read') && (
        <p>
          <Link to="/policies">All policies</Link>
        </p>
      )}
    </>
  )
}
