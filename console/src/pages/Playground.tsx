import { useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { listAgents } from '../api/agents.ts'
import { getPolicyOptions, simulate, type Simulation } from '../api/policies.ts'
import { Alert } from '../components/Alert.tsx'
import { Badge, type BadgeTone } from '../components/Badge.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { useMay } from '../lib/me.ts'
import { actionText } from '../lib/policies.ts'
import { reasonText } from '../lib/reasons.ts'
import { useFieldErrors } from '../lib/useFieldErrors.tsx'
import { useLoad } from '../lib/useLoad.ts'

const FIELDS = ['agentId', 'action', 'at'] as const
const when = new Intl.DateTimeFormat(undefined, { dateStyle: 'full', timeStyle: 'short' })

const DECISIONS: Record<Simulation['decision'], { tone: BadgeTone; name: string }> = {
  allowed: { tone: 'ok', name: 'Allowed' },
  approval_required: { tone: 'warn', name: 'A person must approve it first' },
  denied: { tone: 'blocked', name: 'Refused' },
}

/** Asks "what would AgentPass say?" with the rules that are in force now. Nothing happens. */
export default function Playground() {
  const { result, error, retry } = useLoad(async (signal) => {
    const [agents, options] = await Promise.all([listAgents(signal), getPolicyOptions(signal)])
    return { agents, actions: options.actions }
  })
  const [answer, setAnswer] = useState<{ simulation: Simulation; question: string } | null>(null)
  const { ids, errors, formError, busy, save, target, describedBy, errorFor } =
    useFieldErrors<(typeof FIELDS)[number]>(FIELDS)
  const [agentId, setAgentId] = useState('')
  const [action, setAction] = useState('')
  const [at, setAt] = useState('')

  async function submit(event: FormEvent) {
    event.preventDefault()
    setAnswer(null)
    await save(async () => {
      const moment = at === '' ? undefined : new Date(at).toISOString()
      const simulation = await simulate({ agentId: agentId || null, action, at: moment })
      const agent = result?.agents.find((one) => one.id === agentId)?.name ?? 'The agent'
      setAnswer({ simulation, question: `${agent}: ${actionText(action)}` })
    }, {})
  }

  return (
    <section>
      <PageHeader
        title="Playground"
        text="See what AgentPass would decide. Nothing happens: no token, no approval, and no call is counted."
      />
      {error !== null ? (
        <Alert tone="error" onRetry={retry}>
          {error}
        </Alert>
      ) : result === null ? (
        <p className="muted">Loading…</p>
      ) : (
        <form className="app-form" onSubmit={(event) => void submit(event)} noValidate>
          {formError && <Alert tone="error">{formError}</Alert>}
          <div className="field">
            <label htmlFor={`${ids}-agent`}>Agent</label>
            <select
              id={`${ids}-agent`}
              ref={target('agentId')}
              value={agentId}
              aria-invalid={errors.agentId ? true : undefined}
              aria-describedby={describedBy('agentId')}
              onChange={(event) => setAgentId(event.target.value)}
            >
              <option value="">Choose an agent</option>
              {result.agents.map((agent) => (
                <option key={agent.id} value={agent.id}>
                  {agent.name} ({agent.clientId})
                </option>
              ))}
            </select>
            {errorFor('agentId')}
          </div>
          <div className="field">
            <label htmlFor={`${ids}-action`}>Action</label>
            <select
              id={`${ids}-action`}
              ref={target('action')}
              value={action}
              aria-invalid={errors.action ? true : undefined}
              aria-describedby={describedBy('action')}
              onChange={(event) => setAction(event.target.value)}
            >
              <option value="">Choose an action</option>
              {result.actions.map((one) => (
                <option key={one.name} value={one.name}>
                  {actionText(one.name)}
                </option>
              ))}
            </select>
            {errorFor('action')}
          </div>
          <div className="field">
            <label htmlFor={`${ids}-at`}>When</label>
            <input
              id={`${ids}-at`}
              type="datetime-local"
              ref={target('at')}
              value={at}
              aria-invalid={errors.at ? true : undefined}
              aria-describedby={describedBy('at', true)}
              onChange={(event) => setAt(event.target.value)}
            />
            <p className="hint" id={`${ids}-at-hint`}>
              Your own time. Empty means now.
            </p>
            {errorFor('at')}
          </div>
          <div className="actions">
            <button type="submit" className="button primary" disabled={busy}>
              {busy ? 'Asking…' : 'Ask AgentPass'}
            </button>
          </div>
        </form>
      )}
      <div aria-live="polite">{answer && <Decision {...answer} />}</div>
    </section>
  )
}

function Decision({ simulation, question }: { simulation: Simulation; question: string }) {
  const may = useMay()
  const { decision, reasonCode, policy, at } = simulation
  const { tone, name } = DECISIONS[decision]
  return (
    <div className="card">
      <h2>{question}</h2>
      <p>
        <Badge tone={tone}>{name}</Badge>
      </p>
      <p>{reasonText(reasonCode)}.</p>
      {policy !== null && (
        <p>
          Policy:{' '}
          {may('policies:manage') ? <Link to={`/policies/${policy.id}`}>{policy.name}</Link> : <strong>{policy.name}</strong>}
        </p>
      )}
      <p className="muted">
        <time dateTime={at}>{when.format(new Date(at))}</time>. The person must also have allowed the agent this
        permission.
      </p>
    </div>
  )
}
