import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { messageOf } from '../api/client.ts'
import { getAgentOptions, registerAgent, type AgentOptions, type AgentSecret } from '../api/agents.ts'
import { Alert } from '../components/Alert.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { UserPicker, type PickedUser } from '../components/UserPicker.tsx'
import { redirectLines } from '../lib/forms.ts'
import { useFieldErrors } from '../lib/useFieldErrors.tsx'
import { useMay, useMe } from '../lib/me.ts'
import { useLatest } from '../lib/useLatest.ts'

const MAX_NAME = 100
const MAX_URIS_TEXT = 10 * 2048
const DEFAULT_DAYS = 30
// The server allows at most 365 days from now; the end of the chosen day must stay inside that.
const MAX_DAYS = 364

const FIELDS = [
  'name',
  'ownerUserId',
  'allowedScopes',
  'riskyScopes',
  'redirectUris',
  'allowedResources',
  'expiresAt',
] as const
type Field = (typeof FIELDS)[number]

/** "New agent": register MediBot with an owner, what it may do, what is risky, and when it ends (FR-10). */
export default function AgentNew() {
  const navigate = useNavigate()
  const [loadError, setLoadError] = useState<string | null>(null)
  const { result: options } = useLatest('options', getAgentOptions, (error) => setLoadError(messageOf(error)))
  // The secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [created, setCreated] = useState<AgentSecret | null>(null)

  return (
    <section>
      <header className="page-header">
        <p>
          <Link to="/agents">← Agents</Link>
        </p>
        <h1>New agent</h1>
      </header>
      {created ? (
        <SecretOnce
          label="Agent client"
          id={created.agent.clientId}
          secret={created.clientSecret}
          onDone={() => {
            setCreated(null)
            navigate('/agents')
          }}
        />
      ) : loadError ? (
        <Alert tone="error">{loadError}</Alert>
      ) : !options ? (
        <p className="muted">Loading…</p>
      ) : (
        <AgentForm options={options} onCreated={setCreated} />
      )}
    </section>
  )
}

function AgentForm({ options, onCreated }: { options: AgentOptions; onCreated: (created: AgentSecret) => void }) {
  const { ids, errors, formError, busy, save, target, describedBy, errorFor } = useFieldErrors<Field>(FIELDS)
  const me = useMe()
  // A developer registers only agents of their own, and cannot search for people.
  const anyOwner = useMay()('agents:register_any')
  const [name, setName] = useState('')
  const [owner, setOwner] = useState<PickedUser | null>(anyOwner ? null : me)
  const [allowed, setAllowed] = useState<string[]>([])
  const [risky, setRisky] = useState<string[]>([])
  const [uris, setUris] = useState('')
  // With one known API (the usual case) it is ticked already.
  const [apis, setApis] = useState<string[]>(() =>
    options.resources.length === 1 ? [options.resources[0]!.uri] : [],
  )
  const [expiry, setExpiry] = useState(() => localDate(DEFAULT_DAYS))

  function toggleAllowed(scope: string, on: boolean) {
    setAllowed((current) => (on ? [...current.filter((s) => s !== scope), scope] : current.filter((s) => s !== scope)))
    // A risky scope is always one of the allowed ones; some are never without approval.
    const asks = on && options.scopes.some((option) => option.name === scope && option.alwaysRisky)
    setRisky((current) => [...current.filter((s) => s !== scope), ...(asks ? [scope] : [])])
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    const { values, lines } = redirectLines(uris)
    const order = options.scopes.map((scope) => scope.name)
    const agent = {
      name: name.trim(),
      ownerUserId: owner?.id ?? '',
      allowedScopes: order.filter((scope) => allowed.includes(scope)),
      riskyScopes: order.filter((scope) => risky.includes(scope) && allowed.includes(scope)),
      redirectUris: values,
      allowedResources: options.resources.map((api) => api.uri).filter((uri) => apis.includes(uri)),
      expiresAt: endOfLocalDay(expiry),
    }
    await save(async () => onCreated(await registerAgent(agent)), { redirectUris: lines })
  }

  const riskyChoices = options.scopes.filter((scope) => scope.canBeRisky && allowed.includes(scope.name))

  return (
    <form className="app-form" onSubmit={(event) => void submit(event)} noValidate>
      {formError && <Alert tone="error">{formError}</Alert>}

      <div className="field">
        <label htmlFor={`${ids}-name`}>Name</label>
        <input
          id={`${ids}-name`}
          ref={target('name')}
          value={name}
          onChange={(event) => setName(event.target.value)}
          maxLength={MAX_NAME}
          autoComplete="off"
          aria-invalid={errors.name ? true : undefined}
          aria-describedby={describedBy('name', true)}
        />
        <p className="hint" id={`${ids}-name-hint`}>
          Users see it on the consent page, for example “MediBot”.
        </p>
        {errorFor('name')}
      </div>

      {anyOwner ? (
        <UserPicker
          id={`${ids}-owner`}
          label="Owner"
          value={owner}
          onChange={setOwner}
          inputRef={target('ownerUserId')}
          invalid={Boolean(errors.ownerUserId)}
          describedBy={describedBy('ownerUserId')}
        >
          {errorFor('ownerUserId')}
        </UserPicker>
      ) : (
        <div className="field">
          <span className="label">Owner</span>
          <p className="chosen">
            <strong>{me.email}</strong> <span className="muted">You own the agents you register.</span>
          </p>
          {errorFor('ownerUserId')}
        </div>
      )}

      <fieldset aria-describedby={describedBy('allowedScopes')}>
        <legend>Allowed scopes (what it could ever do)</legend>
        {options.scopes.map((scope, index) => (
          <label className="check" key={scope.name}>
            <input
              type="checkbox"
              ref={index === 0 ? target('allowedScopes') : undefined}
              checked={allowed.includes(scope.name)}
              onChange={(event) => toggleAllowed(scope.name, event.target.checked)}
            />
            <code>{scope.name}</code>
            <span className="muted">— {scope.description}</span>
          </label>
        ))}
        {errorFor('allowedScopes')}
      </fieldset>

      <fieldset aria-describedby={describedBy('riskyScopes', true)}>
        <legend>Risky scopes (the user approves each action)</legend>
        <p className="hint" id={`${ids}-riskyScopes-hint`}>
          Only from the allowed scopes. Users never allow these in advance; the agent asks each time.
        </p>
        {riskyChoices.length === 0 && <p className="muted">Tick allowed scopes first.</p>}
        {riskyChoices.map((scope, index) => (
          <label className="check" key={scope.name}>
            <input
              type="checkbox"
              ref={index === 0 ? target('riskyScopes') : undefined}
              checked={risky.includes(scope.name)}
              disabled={scope.alwaysRisky}
              onChange={(event) =>
                setRisky((current) =>
                  event.target.checked ? [...current, scope.name] : current.filter((s) => s !== scope.name),
                )
              }
            />
            <code>{scope.name}</code>
            <span className="muted">
              — {scope.description}
              {scope.alwaysRisky && ' (always needs approval)'}
            </span>
          </label>
        ))}
        {errorFor('riskyScopes')}
      </fieldset>

      <div className="field">
        <label htmlFor={`${ids}-uris`}>Redirect URIs</label>
        <textarea
          id={`${ids}-uris`}
          ref={target('redirectUris')}
          value={uris}
          onChange={(event) => setUris(event.target.value)}
          rows={3}
          maxLength={MAX_URIS_TEXT}
          spellCheck={false}
          autoComplete="off"
          aria-invalid={errors.redirectUris ? true : undefined}
          aria-describedby={describedBy('redirectUris', true)}
        />
        <p className="hint" id={`${ids}-redirectUris-hint`}>
          Where users come back after giving the agent permission. One per line; https, or http only for localhost.
        </p>
        {errorFor('redirectUris')}
      </div>

      <fieldset aria-describedby={describedBy('allowedResources', true)}>
        <legend>APIs (what its delegated tokens can be for)</legend>
        {options.resources.length === 0 && (
          <p className="muted">No API is configured on the server (agentpass.resources), so no agent can be added.</p>
        )}
        {options.resources.map((api, index) => (
          <label className="check" key={api.uri}>
            <input
              type="checkbox"
              ref={index === 0 ? target('allowedResources') : undefined}
              checked={apis.includes(api.uri)}
              onChange={(event) =>
                setApis((current) =>
                  event.target.checked ? [...current.filter((uri) => uri !== api.uri), api.uri]
                    : current.filter((uri) => uri !== api.uri),
                )
              }
            />
            <span>{api.name}</span>
            <code className="muted">{api.uri}</code>
          </label>
        ))}
        <p className="hint" id={`${ids}-allowedResources-hint`}>
          Its delegated tokens are only ever addressed to these APIs, and hold only scopes they accept.
        </p>
        {errorFor('allowedResources')}
      </fieldset>

      <div className="field">
        <label htmlFor={`${ids}-expiry`}>Permission ends on</label>
        <input
          id={`${ids}-expiry`}
          type="date"
          ref={target('expiresAt')}
          value={expiry}
          min={localDate(1)}
          max={localDate(MAX_DAYS)}
          onChange={(event) => setExpiry(event.target.value)}
          aria-invalid={errors.expiresAt ? true : undefined}
          aria-describedby={describedBy('expiresAt', true)}
        />
        <p className="hint" id={`${ids}-expiresAt-hint`}>
          At the end of that day the agent stops. At most one year from today.
        </p>
        {errorFor('expiresAt')}
      </div>

      <div className="actions">
        <button type="submit" className="button primary" disabled={busy}>
          {busy ? 'Registering…' : 'Register agent'}
        </button>
      </div>
    </form>
  )
}

/** YYYY-MM-DD for today plus some days, in the admin's own time zone. */
function localDate(daysFromToday: number): string {
  const date = new Date()
  date.setDate(date.getDate() + daysFromToday)
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

/** The last second of that local day, as an ISO instant; empty for no date (the server then says so). */
function endOfLocalDay(value: string): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  if (!match) {
    return ''
  }
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]), 23, 59, 59).toISOString()
}
