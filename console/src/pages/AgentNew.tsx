import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { messageOf } from '../api/client.ts'
import { getAgentOptions, registerAgent, type AgentOptions, type AgentSecret } from '../api/agents.ts'
import { searchUsers, type UserView } from '../api/users.ts'
import { Alert } from '../components/Alert.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { problemToFields, redirectLines, type FieldErrors } from '../lib/forms.ts'

const OWNER_SEARCH_DELAY_MS = 300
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
  const [options, setOptions] = useState<AgentOptions | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  // The secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [created, setCreated] = useState<AgentSecret | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    getAgentOptions(controller.signal)
      .then((found) => !controller.signal.aborted && setOptions(found))
      .catch((error: unknown) => !controller.signal.aborted && setLoadError(messageOf(error)))
    return () => controller.abort()
  }, [])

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
  const ids = useId()
  const [name, setName] = useState('')
  const [owner, setOwner] = useState<UserView | null>(null)
  const [allowed, setAllowed] = useState<string[]>([])
  const [risky, setRisky] = useState<string[]>([])
  const [uris, setUris] = useState('')
  const [resources, setResources] = useState('')
  const [expiry, setExpiry] = useState(() => localDate(DEFAULT_DAYS))
  const [errors, setErrors] = useState<FieldErrors<Field>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const saving = useRef(false)
  const targets = useRef<Partial<Record<Field, HTMLElement | null>>>({})
  const [focusRequest, setFocusRequest] = useState(0)

  useEffect(() => {
    if (focusRequest === 0) {
      return
    }
    const first = FIELDS.find((field) => errors[field])
    if (first) {
      targets.current[first]?.focus()
    }
  }, [focusRequest, errors])

  function toggleAllowed(scope: string, on: boolean) {
    setAllowed((current) => (on ? [...current.filter((s) => s !== scope), scope] : current.filter((s) => s !== scope)))
    if (!on) {
      // A risky scope is always one of the allowed ones.
      setRisky((current) => current.filter((s) => s !== scope))
    }
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (saving.current) {
      return
    }
    const { values, lines } = redirectLines(uris)
    const apis = redirectLines(resources)
    const order = options.scopes.map((scope) => scope.name)
    saving.current = true
    setBusy(true)
    setErrors({})
    setFormError(null)
    try {
      onCreated(
        await registerAgent({
          name: name.trim(),
          ownerUserId: owner?.id ?? '',
          allowedScopes: order.filter((scope) => allowed.includes(scope)),
          riskyScopes: order.filter((scope) => risky.includes(scope) && allowed.includes(scope)),
          redirectUris: values,
          allowedResources: apis.values,
          expiresAt: endOfLocalDay(expiry),
        }),
      )
    } catch (error) {
      const mapped = problemToFields(error, FIELDS, { redirectUris: lines, allowedResources: apis.lines })
      setErrors(mapped.fields)
      setFormError(mapped.message)
      setFocusRequest((count) => count + 1)
    } finally {
      saving.current = false
      setBusy(false)
    }
  }

  const describedBy = (field: Field, hasHint = false) =>
    [errors[field] ? `${ids}-${field}-error` : null, hasHint ? `${ids}-${field}-hint` : null].filter(Boolean).join(' ') ||
    undefined
  const errorFor = (field: Field) =>
    errors[field] && (
      <ul className="field-error" id={`${ids}-${field}-error`}>
        {errors[field].map((text) => (
          <li key={text}>{text}</li>
        ))}
      </ul>
    )
  const riskyChoices = options.scopes.filter((scope) => scope.canBeRisky && allowed.includes(scope.name))

  return (
    <form className="app-form" onSubmit={(event) => void submit(event)} noValidate>
      {formError && <Alert tone="error">{formError}</Alert>}

      <div className="field">
        <label htmlFor={`${ids}-name`}>Name</label>
        <input
          id={`${ids}-name`}
          ref={(element) => {
            targets.current.name = element
          }}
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

      <OwnerPicker
        id={`${ids}-owner`}
        owner={owner}
        onChange={setOwner}
        inputRef={(element) => {
          targets.current.ownerUserId = element
        }}
        invalid={Boolean(errors.ownerUserId)}
        describedBy={describedBy('ownerUserId')}
      >
        {errorFor('ownerUserId')}
      </OwnerPicker>

      <fieldset aria-describedby={describedBy('allowedScopes')}>
        <legend>Allowed scopes (what it could ever do)</legend>
        {options.scopes.map((scope, index) => (
          <label className="check" key={scope.name}>
            <input
              type="checkbox"
              ref={(element) => {
                if (index === 0) {
                  targets.current.allowedScopes = element
                }
              }}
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
              ref={(element) => {
                if (index === 0) {
                  targets.current.riskyScopes = element
                }
              }}
              checked={risky.includes(scope.name)}
              onChange={(event) =>
                setRisky((current) =>
                  event.target.checked ? [...current, scope.name] : current.filter((s) => s !== scope.name),
                )
              }
            />
            <code>{scope.name}</code>
            <span className="muted">— {scope.description}</span>
          </label>
        ))}
        {errorFor('riskyScopes')}
      </fieldset>

      <div className="field">
        <label htmlFor={`${ids}-uris`}>Redirect URIs</label>
        <textarea
          id={`${ids}-uris`}
          ref={(element) => {
            targets.current.redirectUris = element
          }}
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

      <div className="field">
        <label htmlFor={`${ids}-resources`}>API resources</label>
        <textarea
          id={`${ids}-resources`}
          ref={(element) => {
            targets.current.allowedResources = element
          }}
          value={resources}
          onChange={(event) => setResources(event.target.value)}
          rows={2}
          maxLength={5 * 2048}
          spellCheck={false}
          autoComplete="off"
          placeholder="https://mcp.medibot.local"
          aria-invalid={errors.allowedResources ? true : undefined}
          aria-describedby={describedBy('allowedResources', true)}
        />
        <p className="hint" id={`${ids}-allowedResources-hint`}>
          The APIs the agent calls for users, one per line, up to 5. Its delegated tokens are only ever addressed
          to these.
        </p>
        {errorFor('allowedResources')}
      </div>

      <div className="field">
        <label htmlFor={`${ids}-expiry`}>Permission ends on</label>
        <input
          id={`${ids}-expiry`}
          type="date"
          ref={(element) => {
            targets.current.expiresAt = element
          }}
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

interface OwnerPickerProps {
  id: string
  owner: UserView | null
  onChange: (owner: UserView | null) => void
  inputRef: (element: HTMLInputElement | null) => void
  invalid: boolean
  describedBy?: string
  children?: ReactNode
}

/** Find the owner by email (debounced; a newer search cancels the older one). Disabled accounts cannot be picked. */
function OwnerPicker({ id, owner, onChange, inputRef, invalid, describedBy, children }: OwnerPickerProps) {
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<UserView[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const search = query.trim()
    if (owner || search.length < 2) {
      return undefined
    }
    const controller = new AbortController()
    const timer = window.setTimeout(() => {
      searchUsers(search, 0, controller.signal)
        .then((page) => {
          if (!controller.signal.aborted) {
            setResults(page.items)
            setError(null)
          }
        })
        .catch((failure: unknown) => {
          if (!controller.signal.aborted) {
            setError(messageOf(failure))
          }
        })
    }, OWNER_SEARCH_DELAY_MS)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [query, owner])

  if (owner) {
    return (
      <div className="field">
        <span className="label" id={`${id}-label`}>
          Owner
        </span>
        <p className="chosen" aria-labelledby={`${id}-label`}>
          <strong>{owner.email}</strong>{' '}
          <button type="button" className="button" onClick={() => onChange(null)}>
            Change
          </button>
        </p>
        {children}
      </div>
    )
  }
  return (
    <div className="field">
      <label htmlFor={id}>Owner (search by email)</label>
      <input
        id={id}
        ref={inputRef}
        type="search"
        value={query}
        onChange={(event) => {
          setQuery(event.target.value)
          if (event.target.value.trim().length < 2) {
            setResults(null)
          }
        }}
        autoComplete="off"
        spellCheck={false}
        maxLength={320}
        aria-invalid={invalid ? true : undefined}
        aria-describedby={describedBy}
      />
      {error && <p className="field-error">{error}</p>}
      {results && results.length === 0 && <p className="muted">No account matches.</p>}
      {results && results.length > 0 && (
        <ul className="plain-list owner-results" aria-label="Matching accounts">
          {results.map((user) => (
            <li key={user.id}>
              <button
                type="button"
                className="button"
                disabled={user.disabled}
                onClick={() => {
                  onChange(user)
                  setQuery('')
                  setResults(null)
                }}
              >
                {user.email}
                {user.disabled && ' (disabled)'}
              </button>
            </li>
          ))}
        </ul>
      )}
      {children}
    </div>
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
