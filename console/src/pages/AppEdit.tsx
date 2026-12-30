import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import { getClient, rotateSecret, updateClient, type ClientView } from '../api/clients.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { AppForm } from '../components/AppForm.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { useConfirm } from '../lib/useConfirm.tsx'
import { useOptions } from './useOptions.ts'

type Loaded = { kind: 'loading' } | { kind: 'ready'; app: ClientView } | { kind: 'failed'; text: string }

/** "Edit app": change what may change, and give a confidential app a new secret. */
export default function AppEdit() {
  const { id = '' } = useParams()
  const { options, error: optionsError } = useOptions()
  const [loaded, setLoaded] = useState<Loaded>({ kind: 'loading' })
  const [message, setMessage] = useState<AlertMessage | null>(null)
  // The new secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [secret, setSecret] = useState<string | null>(null)
  const [rotating, setRotating] = useState(false)
  const { ask, dialog } = useConfirm()

  useEffect(() => {
    const controller = new AbortController()
    getClient(id, controller.signal)
      .then((app) => {
        if (!controller.signal.aborted) {
          setLoaded({ kind: 'ready', app })
        }
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          const text = error instanceof ApiError && error.status === 404 ? 'No such app.' : messageOf(error)
          setLoaded({ kind: 'failed', text })
        }
      })
    return () => controller.abort()
  }, [id])

  async function rotate(app: ClientView) {
    const question = {
      title: `Make a new secret for ${app.name}?`,
      text: 'The old secret stops working at once: every server that uses it must get the new one.',
      yes: 'Make a new secret',
      danger: true,
    }
    if (rotating || !(await ask(question))) {
      return
    }
    setRotating(true)
    setMessage(null)
    try {
      const created = await rotateSecret(app.id)
      setSecret(created.clientSecret ?? null)
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setRotating(false)
    }
  }

  const app = loaded.kind === 'ready' ? loaded.app : null

  return (
    <section>
      <header className="page-header with-action">
        <div>
          <p>
            <Link to="/apps">← Apps</Link>
          </p>
          <h1>{app ? `Edit ${app.name}` : 'Edit app'}</h1>
        </div>
        {app?.type === 'confidential' && !secret && (
          <button type="button" className="button" disabled={rotating} onClick={() => void rotate(app)}>
            {rotating ? 'Rotating…' : 'Rotate secret'}
          </button>
        )}
      </header>

      {dialog}
      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      {loaded.kind === 'failed' && <Alert tone="error">{loaded.text}</Alert>}
      {optionsError && <Alert tone="error">{optionsError}</Alert>}
      {(loaded.kind === 'loading' || (!options && !optionsError)) && loaded.kind !== 'failed' && (
        <p className="muted">Loading…</p>
      )}

      {app && secret && (
        <SecretOnce
          label="Client"
          id={app.id}
          secret={secret}
          onDone={() => {
            setSecret(null)
            setMessage({ tone: 'success', text: 'The new secret is active; the old one no longer works.' })
          }}
        />
      )}

      {app && options && !secret && (
        <AppForm
          mode="edit"
          initial={app}
          options={options}
          submitLabel="Save changes"
          onSubmit={async (input) => {
            setMessage(null)
            const updated = await updateClient(app.id, {
              name: input.name,
              redirectUris: input.redirectUris,
              allowedScopes: input.allowedScopes,
              grantTypes: input.grantTypes,
              requirePkce: input.requirePkce,
            })
            setLoaded({ kind: 'ready', app: updated })
            setMessage({ tone: 'success', text: 'Saved. Removed scopes stop working at the next token refresh.' })
          }}
        />
      )}
    </section>
  )
}
