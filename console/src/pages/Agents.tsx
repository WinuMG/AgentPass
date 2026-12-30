import { Link, useSearchParams } from 'react-router'
import { listAgents } from '../api/agents.ts'
import { AgentStatus, Permissions } from '../components/AgentStatus.tsx'
import { Alert } from '../components/Alert.tsx'
import { DataTable } from '../components/DataTable.tsx'
import { EmptyState } from '../components/EmptyState.tsx'
import { BotIcon } from '../components/icons.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { endsSoon } from '../lib/agents.ts'
import { useMay } from '../lib/me.ts'
import { useAgentActions } from '../lib/useAgentActions.tsx'
import { useLoad } from '../lib/useLoad.ts'

/** AI agents: who owns each one, what it may do, which actions a person must approve, until when (FR-10). */
export default function Agents() {
  const may = useMay()
  const [params, setParams] = useSearchParams()
  const onlyEnding = params.get('show') === 'ending'
  const { result: agents, error, retry } = useLoad(listAgents)
  const { buttons, dialogs, secret, message } = useAgentActions(retry)
  const shown = agents?.filter((agent) => !onlyEnding || endsSoon(agent)) ?? null

  const register = may('agents:register') && (
    <Link className="button primary" to="/agents/new">
      New agent
    </Link>
  )

  return (
    <section>
      <PageHeader
        title="Agents"
        text="AI agents with an owner, what they may do, and an end date. Open one to see its rules."
        action={register}
      />

      {message && <Alert tone={message.tone}>{message.text}</Alert>}
      {secret}
      {error !== null && (
        <Alert tone="error" onRetry={retry}>
          {error}
        </Alert>
      )}

      {!secret && error === null && (
        <>
          {onlyEnding && (
            <div className="toolbar">
              <span className="muted">Only agents that stop within 7 days</span>
              <button type="button" className="button" onClick={() => setParams({}, { replace: true })}>
                Show all agents
              </button>
            </div>
          )}
          <DataTable
            label="Agents"
            rows={shown}
            rowKey={(agent) => agent.id}
            columns={[
              {
                title: 'Name',
                cell: (agent) => (
                  <span>
                    <Link className="row-link" to={`/agents/${agent.id}`}>
                      {agent.name}
                    </Link>
                    <code className="second-line">{agent.clientId}</code>
                  </span>
                ),
              },
              { title: 'Status', cell: (agent) => <AgentStatus status={agent.status} /> },
              { title: 'Owner', cell: (agent) => agent.ownerEmail ?? <span className="muted">account deleted</span> },
              {
                title: 'May do',
                cell: (agent) => <Permissions allowed={agent.allowedScopes} risky={agent.riskyScopes} />,
              },
              {
                title: 'Ends',
                cell: (agent) => (
                  <time dateTime={agent.expiresAt}>{new Date(agent.expiresAt).toLocaleDateString()}</time>
                ),
              },
            ]}
            actions={may('agents:manage') ? buttons : undefined}
            empty={
              onlyEnding ? (
                <EmptyState icon={<BotIcon />} title="No agent ends soon." text="Every active agent has more than 7 days." />
              ) : (
                <EmptyState
                  icon={<BotIcon />}
                  title="No agents yet."
                  text="An agent gets its own identity, an owner, and a list of what it may do."
                />
              )
            }
          />
        </>
      )}
      {dialogs}
    </section>
  )
}
