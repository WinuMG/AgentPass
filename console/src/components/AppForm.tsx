import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { ApiError, messageOf } from '../api/client.ts'
import type { AppType, ClientView, NewApp, Options } from '../api/clients.ts'
import { Alert } from './Alert.tsx'

// The server's limits (lk.agentpass.admin.ClientRules). The server is still the only judge.
const MAX_ID = 100
const MAX_NAME = 200
const MAX_URIS_TEXT = 10 * 2048
const CLIENT_CREDENTIALS = 'client_credentials'

/** The fields, in the order they appear: the first one with an error gets the focus. */
const FIELDS = ['id', 'name', 'type', 'redirectUris', 'allowedScopes', 'grantTypes', 'requirePkce'] as const
type Field = (typeof FIELDS)[number]
type FieldErrors = Partial<Record<Field, string[]>>

interface AppFormProps {
  mode: 'create' | 'edit'
  /** The app being edited. */
  initial?: ClientView
  options: Options
  submitLabel: string
  /** Throws an ApiError when the server refuses; the form shows it next to the right field. */
  onSubmit: (app: NewApp) => Promise<void>
}

/** The app form for both "New app" and "Edit app". */
export function AppForm({ mode, initial, options, submitLabel, onSubmit }: AppFormProps) {
  const ids = useId()
  const [id, setId] = useState(initial?.id ?? '')
  const [name, setName] = useState(initial?.name ?? '')
  const [type, setType] = useState<AppType>(initial?.type ?? 'confidential')
  const [uris, setUris] = useState(initial?.redirectUris.join('\n') ?? '')
  const [scopes, setScopes] = useState<string[]>(initial?.allowedScopes ?? [])
  const [grants, setGrants] = useState<string[]>(initial?.grantTypes ?? ['authorization_code'])
  const [requirePkce, setRequirePkce] = useState(initial?.requirePkce ?? true)
  const [errors, setErrors] = useState<FieldErrors>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const saving = useRef(false)
  const focusTargets = useRef<Partial<Record<Field, HTMLElement | null>>>({})
  const [focusRequest, setFocusRequest] = useState(0)

  const isPublic = type === 'public'

  useEffect(() => {
    if (focusRequest === 0) {
      return
    }
    const first = FIELDS.find((field) => errors[field])
    if (first) {
      focusTargets.current[first]?.focus()
    }
  }, [focusRequest, errors])

  function chooseType(next: AppType) {
    setType(next)
    if (next === 'public') {
      // A public app cannot keep a secret: PKCE is all it has, and it cannot act as a program.
      setRequirePkce(true)
      setGrants((current) => current.filter((grant) => grant !== CLIENT_CREDENTIALS))
    }
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (saving.current) {
      return
    }
    const { values, lines } = redirectLines(uris)
    const app: NewApp = {
      id: mode === 'create' ? id.trim() || generatedId(name) : (initial?.id ?? ''),
      type,
      name: name.trim(),
      redirectUris: values,
      // In the server's order, whatever order they were ticked in.
      allowedScopes: options.scopes.map((scope) => scope.name).filter((scope) => scopes.includes(scope)),
      grantTypes: options.grantTypes.filter((grant) => grants.includes(grant)),
      requirePkce: isPublic || requirePkce,
    }
    saving.current = true
    setBusy(true)
    setErrors({})
    setFormError(null)
    try {
      await onSubmit(app)
    } catch (error) {
      const mapped = problemToFields(error, lines)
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

  return (
    <form className="app-form" onSubmit={(event) => void submit(event)} noValidate>
      {formError && <Alert tone="error">{formError}</Alert>}

      {mode === 'create' ? (
        <Labelled id={`${ids}-id`} label="Client id (optional)">
          <input
            id={`${ids}-id`}
            ref={(element) => {
              focusTargets.current.id = element
            }}
            value={id}
            onChange={(event) => setId(event.target.value)}
            maxLength={MAX_ID}
            autoComplete="off"
            spellCheck={false}
            aria-invalid={errors.id ? true : undefined}
            aria-describedby={describedBy('id', true)}
          />
          <p className="hint" id={`${ids}-id-hint`}>
            3 to 100 characters: a–z, 0–9 and “-”, not starting with “-”. Leave it empty to make one from the name.
            It cannot be changed later.
          </p>
          {errorFor('id')}
        </Labelled>
      ) : (
        <dl className="facts">
          <dt>Client id</dt>
          <dd>
            <code>{initial?.id}</code>
          </dd>
          <dt>Type</dt>
          <dd>
            {type} <span className="muted">(the id and type of an app cannot change; create a new app instead)</span>
          </dd>
        </dl>
      )}

      <Labelled id={`${ids}-name`} label="Name">
        <input
          id={`${ids}-name`}
          ref={(element) => {
            focusTargets.current.name = element
          }}
          value={name}
          onChange={(event) => setName(event.target.value)}
          maxLength={MAX_NAME}
          autoComplete="off"
          required
          aria-invalid={errors.name ? true : undefined}
          aria-describedby={describedBy('name', true)}
        />
        <p className="hint" id={`${ids}-name-hint`}>
          Users see this name on the consent page.
        </p>
        {errorFor('name')}
      </Labelled>

      {mode === 'create' && (
        <fieldset aria-describedby={describedBy('type')}>
          <legend>Type</legend>
          <label className="check">
            <input
              type="radio"
              name="type"
              ref={(element) => {
                focusTargets.current.type = element
              }}
              checked={type === 'confidential'}
              onChange={() => chooseType('confidential')}
            />
            <span>
              Confidential <span className="muted">— runs on a server and keeps a secret</span>
            </span>
          </label>
          <label className="check">
            <input type="radio" name="type" checked={isPublic} onChange={() => chooseType('public')} />
            <span>
              Public <span className="muted">— runs in a browser or on a phone; no secret, PKCE only</span>
            </span>
          </label>
          {errorFor('type')}
        </fieldset>
      )}

      <Labelled id={`${ids}-uris`} label="Redirect URIs">
        <textarea
          id={`${ids}-uris`}
          ref={(element) => {
            focusTargets.current.redirectUris = element
          }}
          value={uris}
          onChange={(event) => setUris(event.target.value)}
          rows={4}
          maxLength={MAX_URIS_TEXT}
          spellCheck={false}
          autoComplete="off"
          aria-invalid={errors.redirectUris ? true : undefined}
          aria-describedby={describedBy('redirectUris', true)}
        />
        <p className="hint" id={`${ids}-redirectUris-hint`}>
          One per line, up to 10. Exact URLs on https (plain http only for localhost), no wildcards or #fragments.
          Needed for the authorization code flow.
        </p>
        {errorFor('redirectUris')}
      </Labelled>

      <fieldset aria-describedby={describedBy('allowedScopes')}>
        <legend>Allowed scopes</legend>
        {options.scopes.map((scope, index) => (
          <label className="check" key={scope.name}>
            <input
              type="checkbox"
              ref={(element) => {
                if (index === 0) {
                  focusTargets.current.allowedScopes = element
                }
              }}
              checked={scopes.includes(scope.name)}
              onChange={(event) => setScopes(toggle(scopes, scope.name, event.target.checked))}
            />
            <span>
              <code>{scope.name}</code> <span className="muted">— {scope.description}</span>
              {scope.userOnly && <span className="muted"> (people only)</span>}
            </span>
          </label>
        ))}
        {errorFor('allowedScopes')}
      </fieldset>

      <fieldset aria-describedby={describedBy('grantTypes')}>
        <legend>Grant types</legend>
        {options.grantTypes.map((grant, index) => {
          const unavailable = isPublic && grant === CLIENT_CREDENTIALS
          return (
            <label className={`check${unavailable ? ' disabled' : ''}`} key={grant}>
              <input
                type="checkbox"
                ref={(element) => {
                  if (index === 0) {
                    focusTargets.current.grantTypes = element
                  }
                }}
                checked={grants.includes(grant)}
                disabled={unavailable}
                onChange={(event) => setGrants(toggle(grants, grant, event.target.checked))}
              />
              <span>
                <code>{grant}</code>
                {unavailable && <span className="muted"> — only for confidential apps</span>}
              </span>
            </label>
          )
        })}
        {errorFor('grantTypes')}
      </fieldset>

      <fieldset aria-describedby={describedBy('requirePkce')}>
        <legend>Security</legend>
        <label className={`check${isPublic ? ' disabled' : ''}`}>
          <input
            type="checkbox"
            ref={(element) => {
              focusTargets.current.requirePkce = element
            }}
            checked={isPublic || requirePkce}
            disabled={isPublic}
            onChange={(event) => setRequirePkce(event.target.checked)}
          />
          <span>
            Require PKCE
            {isPublic && <span className="muted"> — always on for public apps</span>}
          </span>
        </label>
        {!isPublic && !requirePkce && (
          <p className="warning">
            Only for confidential apps that send an OpenID nonce (for example the conformance suite).
          </p>
        )}
        {errorFor('requirePkce')}
      </fieldset>

      <div className="actions">
        <button type="submit" className="button primary" disabled={busy}>
          {busy ? 'Saving…' : submitLabel}
        </button>
      </div>
    </form>
  )
}

function Labelled({ id, label, children }: { id: string; label: string; children: ReactNode }) {
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {children}
    </div>
  )
}

function toggle(values: string[], value: string, on: boolean): string[] {
  return on ? [...values.filter((item) => item !== value), value] : values.filter((item) => item !== value)
}

/** The non-empty lines, trimmed, and the textarea line number each came from (for "Line 3: …"). */
function redirectLines(text: string): { values: string[]; lines: number[] } {
  const values: string[] = []
  const lines: number[] = []
  text.split(/\r?\n/).forEach((line, index) => {
    const value = line.trim()
    if (value) {
      values.push(value)
      lines.push(index + 1)
    }
  })
  return { values, lines }
}

/** A client id from the name, with a random ending so two apps called the same never clash. */
function generatedId(name: string): string {
  const slug = name
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 80)
  const random = Array.from(crypto.getRandomValues(new Uint8Array(3)), (byte) =>
    byte.toString(16).padStart(2, '0'),
  ).join('')
  return `${slug || 'app'}-${random}`
}

const REDIRECT_LINE = /^redirectUris\[(\d+)]$/

/** Turns a refusal into messages next to fields; anything else becomes the one form message. */
function problemToFields(error: unknown, lines: number[]): { fields: FieldErrors; message: string | null } {
  if (!(error instanceof ApiError)) {
    return { fields: {}, message: messageOf(error) }
  }
  if (error.code === 'client_exists') {
    return { fields: { id: [error.message] }, message: null }
  }
  const fields: FieldErrors = {}
  const unknown: string[] = []
  const add = (field: Field, text: string) => {
    fields[field] = [...(fields[field] ?? []), text]
  }
  for (const [key, text] of Object.entries(error.problem.errors ?? {})) {
    const line = REDIRECT_LINE.exec(key)
    if (line) {
      add('redirectUris', `Line ${lines[Number(line[1])] ?? Number(line[1]) + 1}: ${text}`)
    } else if ((FIELDS as readonly string[]).includes(key)) {
      add(key as Field, text)
    } else {
      unknown.push(text)
    }
  }
  if (Object.keys(fields).length === 0) {
    return { fields, message: unknown.length > 0 ? unknown.join(' ') : error.message }
  }
  return { fields, message: unknown.length > 0 ? unknown.join(' ') : 'Some fields need a change.' }
}
