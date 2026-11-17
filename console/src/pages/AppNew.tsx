import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { createClient, type ClientView } from '../api/clients.ts'
import { Alert } from '../components/Alert.tsx'
import { AppForm } from '../components/AppForm.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { useOptions } from './useOptions.ts'

type Done = { app: ClientView; secret?: string }

/** "New app": the form, then the secret once (confidential) or "Created" (public). */
export default function AppNew() {
  const navigate = useNavigate()
  const { options, error } = useOptions()
  // The secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [done, setDone] = useState<Done | null>(null)

  return (
    <section>
      <header className="page-header">
        <p>
          <Link to="/apps">← Apps</Link>
        </p>
        <h1>New app</h1>
      </header>

      {done?.secret ? (
        <SecretOnce
          label="Client"
          id={done.app.id}
          secret={done.secret}
          onDone={() => {
            setDone(null)
            navigate('/apps')
          }}
        />
      ) : done ? (
        <section className="secret-once" aria-labelledby="created-title">
          <h2 id="created-title">Created</h2>
          <p>
            The public app <code>{done.app.id}</code> is ready. It has no secret: it proves itself with PKCE.
          </p>
          <Link className="button primary" to="/apps">
            Back to apps
          </Link>
        </section>
      ) : error ? (
        <Alert tone="error">{error}</Alert>
      ) : !options ? (
        <p className="muted">Loading…</p>
      ) : (
        <AppForm
          mode="create"
          options={options}
          submitLabel="Create app"
          onSubmit={async (app) => {
            const created = await createClient(app)
            setDone({ app: created.client, secret: created.clientSecret })
          }}
        />
      )}
    </section>
  )
}
