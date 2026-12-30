import { useState, type FormEvent, type ReactNode } from 'react'
import { useNavigate, useParams } from 'react-router'
import { listAgents, type AgentView } from '../api/agents.ts'
import { ApiError, messageOf } from '../api/client.ts'
import {
  changePolicy,
  createPolicy,
  getPolicy,
  getPolicyOptions,
  type PolicyConfig,
  type PolicyDraft,
  type PolicyOptions,
  type PolicyType,
  type PolicyView,
} from '../api/policies.ts'
import { Alert } from '../components/Alert.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { POLICY_TYPES, actionText } from '../lib/policies.ts'
import { useFieldErrors } from '../lib/useFieldErrors.tsx'
import { useLatest } from '../lib/useLatest.ts'

const MAX_NAME = 120
const FIELDS = ['type', 'name', 'scopes', 'actions', 'start', 'end', 'timeZone', 'agentIds'] as const
type Field = (typeof FIELDS)[number]
const TIME_ZONES = Intl.supportedValuesOf('timeZone')

interface Loaded {
  options: PolicyOptions
  agents: AgentView[]
  policy: PolicyView | null
}

/** "New policy" and "Change policy": the settings change with the kind of policy. */
export default function PolicyForm() {
  const { id } = useParams()
  const [reloads, setReloads] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const { result, loading } = useLatest<Loaded>(
    `${id ?? 'new'} ${reloads}`,
    async (signal) => {
      const [options, agents, policy] = await Promise.all([
        getPolicyOptions(signal),
        listAgents(signal),
        id === undefined ? null : getPolicy(id, signal),
      ])
      return { options, agents, policy }
    },
    (failure) => setError(messageOf(failure)),
  )
  const reload = () => {
    setError(null)
    setReloads((count) => count + 1)
  }

  return (
    <section>
      <PageHeader
        title={id === undefined ? 'New policy' : 'Change policy'}
        text="It counts for the agent's next action."
        back={{ to: '/policies', label: 'Policies' }}
      />
      {error !== null ? (
        <Alert tone="error" onRetry={reload}>
          {error}
        </Alert>
      ) : result === null || loading ? (
        <p className="muted">Loading…</p>
      ) : (
        <Form key={result.policy?.version} {...result} onReload={reload} />
      )}
    </section>
  )
}

function Form({ options, agents, policy, onReload }: Loaded & { onReload: () => void }) {
  const navigate = useNavigate()
  const { ids, errors, formError, busy, save, target, describedBy, errorFor } = useFieldErrors<Field>(FIELDS)
  // Settings that cannot be read are not guessed: the person fills them in again.
  const saved: Partial<Record<string, unknown>> = policy?.readable ? { ...policy.config } : {}
  const names = (key: string) => (saved[key] as string[] | undefined) ?? []
  const text = (key: string, otherwise: string) => (saved[key] as string | undefined) ?? otherwise

  const [type, setType] = useState<PolicyType>(policy?.type ?? 'ACTION_APPROVAL')
  const [name, setName] = useState(policy?.name ?? '')
  const [scopes, setScopes] = useState<string[]>(names('scopes'))
  const [actions, setActions] = useState<string[]>(policy ? names('actions') : ['book_appointment'])
  const [start, setStart] = useState(text('start', '08:00'))
  const [end, setEnd] = useState(text('end', '18:00'))
  const [timeZone, setTimeZone] = useState(
    text('timeZone', Intl.DateTimeFormat().resolvedOptions().timeZone),
  )
  const [forAll, setForAll] = useState(policy?.appliesToAll ?? false)
  const [agentIds, setAgentIds] = useState<string[]>(policy?.agents.map((agent) => agent.id) ?? [])
  const [enabled, setEnabled] = useState(policy?.enabled ?? true)
  const [outdated, setOutdated] = useState(false)

  const choices = options.actions.filter((action) => type !== 'ACTION_APPROVAL' || action.canAskApproval)

  function config(): PolicyConfig {
    const chosen = choices.map((action) => action.name).filter((action) => actions.includes(action))
    switch (type) {
      case 'SCOPE_RESTRICTION':
        return { scopes }
      case 'TIME_WINDOW':
        return { actions: chosen, start, end, timeZone }
      case 'ACTION_APPROVAL':
        return { actions: chosen }
    }
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    const draft: PolicyDraft = {
      name: name.trim(),
      type,
      config: config(),
      appliesToAll: forAll,
      agentIds: forAll ? [] : agentIds,
      enabled,
    }
    await save(async () => {
      try {
        await (policy ? changePolicy(policy.id, { ...draft, version: policy.version }) : createPolicy(draft))
      } catch (failure) {
        setOutdated(failure instanceof ApiError && failure.code === 'policy_changed')
        throw failure
      }
      navigate('/policies')
    }, {})
  }

  return (
    <form className="app-form" onSubmit={(event) => void submit(event)} noValidate>
      {formError && (
        <div>
          <Alert tone="error">{formError}</Alert>
          {outdated && (
            <button type="button" className="button" onClick={onReload}>
              Load the newest version
            </button>
          )}
        </div>
      )}
      {policy !== null && !policy.readable && (
        <p className="warning">
          Its settings cannot be read, so it refuses everything now. Fill them in again and save.
        </p>
      )}

      {policy === null ? (
        <fieldset aria-describedby={describedBy('type')}>
          <legend>What should it do?</legend>
          {(Object.keys(POLICY_TYPES) as PolicyType[]).map((kind, index) => (
            <label className="check" key={kind}>
              <input
                type="radio"
                name={`${ids}-type`}
                ref={index === 0 ? target('type') : undefined}
                checked={type === kind}
                onChange={() => setType(kind)}
              />
              <span>
                {POLICY_TYPES[kind].name} <span className="muted">— {POLICY_TYPES[kind].text}</span>
              </span>
            </label>
          ))}
          {errorFor('type')}
        </fieldset>
      ) : (
        <p>
          <strong>{POLICY_TYPES[type].name}</strong> <span className="muted">— {POLICY_TYPES[type].text}</span>
        </p>
      )}

      <div className="field">
        <label htmlFor={`${ids}-name`}>Name</label>
        <input
          id={`${ids}-name`}
          ref={target('name')}
          value={name}
          maxLength={MAX_NAME}
          autoComplete="off"
          aria-invalid={errors.name ? true : undefined}
          aria-describedby={describedBy('name', true)}
          onChange={(event) => setName(event.target.value)}
        />
        <p className="hint" id={`${ids}-name-hint`}>
          Says why, for example “Bookings only while the clinic is open”.
        </p>
        {errorFor('name')}
      </div>

      {type === 'SCOPE_RESTRICTION' ? (
        <Choices
          legend="Forbidden permissions"
          all={options.scopes.map((scope) => ({ value: scope.name, code: true, text: scope.description }))}
          chosen={scopes}
          onChange={setScopes}
          inputRef={target('scopes')}
          describedBy={describedBy('scopes')}
        >
          {errorFor('scopes')}
        </Choices>
      ) : (
        <Choices
          legend={type === 'TIME_WINDOW' ? 'Which actions' : 'Which actions a person approves'}
          all={choices.map((action) => ({ value: action.name, label: actionText(action.name), text: action.scope }))}
          chosen={actions}
          onChange={setActions}
          inputRef={target('actions')}
          describedBy={describedBy('actions')}
        >
          {type === 'ACTION_APPROVAL' && <p className="hint">Paying needs an approval always, without any policy.</p>}
          {errorFor('actions')}
        </Choices>
      )}

      {type === 'TIME_WINDOW' && (
        <fieldset>
          <legend>Allowed hours</legend>
          <div className="hours">
            <div className="field">
              <label htmlFor={`${ids}-start`}>From</label>
              <input id={`${ids}-start`} type="time" ref={target('start')} value={start}
                aria-invalid={errors.start ? true : undefined} aria-describedby={describedBy('start')}
                onChange={(event) => setStart(event.target.value)} />
              {errorFor('start')}
            </div>
            <div className="field">
              <label htmlFor={`${ids}-end`}>Until</label>
              <input id={`${ids}-end`} type="time" ref={target('end')} value={end}
                aria-invalid={errors.end ? true : undefined} aria-describedby={describedBy('end', true)}
                onChange={(event) => setEnd(event.target.value)} />
              {errorFor('end')}
            </div>
          </div>
          <p className="hint" id={`${ids}-end-hint`}>
            {end < start && end !== '' ? 'Until that time the next day. ' : ''}
            It is about when the agent acts, not about the time of the appointment.
          </p>
          <div className="field">
            <label htmlFor={`${ids}-zone`}>Time zone</label>
            <input id={`${ids}-zone`} list={`${ids}-zones`} ref={target('timeZone')} value={timeZone}
              autoComplete="off" spellCheck={false} aria-invalid={errors.timeZone ? true : undefined}
              aria-describedby={describedBy('timeZone')} onChange={(event) => setTimeZone(event.target.value)} />
            <datalist id={`${ids}-zones`}>
              {TIME_ZONES.map((zone) => (
                <option key={zone}>{zone}</option>
              ))}
            </datalist>
            {errorFor('timeZone')}
          </div>
        </fieldset>
      )}

      <fieldset aria-describedby={describedBy('agentIds')}>
        <legend>For which agents</legend>
        <label className="check">
          <input type="radio" name={`${ids}-for`} checked={!forAll} ref={target('agentIds')}
            onChange={() => setForAll(false)} />
          <span>Only these agents</span>
        </label>
        {!forAll && (
          <div className="indented">
            {agents.length === 0 && <p className="muted">No agents yet.</p>}
            {agents.map((agent) => (
              <label className="check" key={agent.id}>
                <input type="checkbox" checked={agentIds.includes(agent.id)}
                  onChange={(event) => setAgentIds(toggled(agentIds, agent.id, event.target.checked))} />
                <span>
                  {agent.name} <code className="muted">{agent.clientId}</code>
                </span>
              </label>
            ))}
            {agents.length > 0 && agentIds.length === 0 && (
              <p className="hint">Without an agent it does nothing yet.</p>
            )}
          </div>
        )}
        <label className="check">
          <input type="radio" name={`${ids}-for`} checked={forAll} onChange={() => setForAll(true)} />
          <span>
            Every agent <span className="muted">— also ones registered later</span>
          </span>
        </label>
        {errorFor('agentIds')}
      </fieldset>

      <label className="check switch">
        <input type="checkbox" role="switch" checked={enabled} aria-checked={enabled}
          onChange={(event) => setEnabled(event.target.checked)} />
        <span>Switched on</span>
      </label>

      <div className="actions">
        <button type="submit" className="button primary" disabled={busy}>
          {busy ? 'Saving…' : 'Save policy'}
        </button>
      </div>
    </form>
  )
}

interface ChoicesProps {
  legend: string
  all: { value: string; label?: string; code?: boolean; text: string }[]
  chosen: string[]
  onChange: (chosen: string[]) => void
  inputRef: (element: HTMLElement | null) => void
  describedBy: string | undefined
  children: ReactNode
}

function Choices({ legend, all, chosen, onChange, inputRef, describedBy, children }: ChoicesProps) {
  return (
    <fieldset aria-describedby={describedBy}>
      <legend>{legend}</legend>
      {all.map((choice, index) => (
        <label className="check" key={choice.value}>
          <input type="checkbox" ref={index === 0 ? inputRef : undefined} checked={chosen.includes(choice.value)}
            onChange={(event) => onChange(toggled(chosen, choice.value, event.target.checked))} />
          <span>
            {choice.code ? <code>{choice.value}</code> : choice.label} <span className="muted">— {choice.text}</span>
          </span>
        </label>
      ))}
      {children}
    </fieldset>
  )
}

const toggled = (chosen: string[], value: string, on: boolean) => [
  ...chosen.filter((other) => other !== value),
  ...(on ? [value] : []),
]
