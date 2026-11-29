import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { messageOf } from '../api/client.ts'
import { deleteClient, listClients, type ClientView } from '../api/clients.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { ConfirmDeleteDialog } from '../components/ConfirmDeleteDialog.tsx'

type Source = 'all' | 'admin' | 'dynamic'
const SOURCES: { value: Source; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'admin', label: 'Added by an admin' },
  { value: 'dynamic', label: 'Self-registered' },
]

/** Apps (OAuth clients): list, and from here new / edit / delete (FR-09); self-registered ones are marked (FR-14). */
export default function Apps() {
  const [params, setParams] = useSearchParams()
  const sourceParam = params.get('source')
  const source: Source = sourceParam === 'admin' || sourceParam === 'dynamic' ? sourceParam : 'all'
  const [apps, setApps] = useState<ClientView[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [deleting, setDeleting] = useState<ClientView | null>(null)
  const [reloads, setReloads] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    listClients(controller.signal)
      .then((found) => {
        if (!controller.signal.aborted) {
          setApps(found)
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

  function deleted(app: ClientView, outcome: 'deleted' | 'gone') {
    setDeleting(null)
    setMessage(
      outcome === 'deleted'
        ? { tone: 'success', text: `${app.name} (${app.id}) was deleted.` }
        : { tone: 'success', text: `${app.name} (${app.id}) was already deleted.` },
    )
    setReloads((count) => count + 1)
  }

  const shown = apps?.filter((app) => source === 'all' || (source === 'dynamic') === app.dynamic) ?? null
  const selfRegistered = apps?.filter((app) => app.dynamic).length ?? 0

  return (
    <section>
      <header className="page-header with-action">
        <div>
          <h1>Apps</h1>
          <p className="muted">OAuth clients allowed to log users in and request tokens.</p>
        </div>
        <Link className="button primary" to="/apps/new">
          New app
        </Link>
      </header>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      <div className="toolbar">
        <fieldset className="segmented">
          <legend className="visually-hidden">Show</legend>
          {SOURCES.map((option) => (
            <label className="check" key={option.value}>
              <input
                type="radio"
                name="source"
                checked={source === option.value}
                onChange={() => setParams(option.value === 'all' ? {} : { source: option.value }, { replace: true })}
              />
              <span>{option.label}</span>
            </label>
          ))}
        </fieldset>
        {apps !== null && selfRegistered > 0 && (
          <span className="muted">
            {selfRegistered === 1 ? '1 app registered itself' : `${selfRegistered} apps registered themselves`}
          </span>
        )}
      </div>

      {apps === null && !failed && <p className="muted">Loading…</p>}
      {apps !== null && apps.length === 0 && <p className="muted">No apps yet.</p>}
      {shown !== null && apps !== null && apps.length > 0 && shown.length === 0 && (
        <p className="muted">
          {source === 'dynamic' ? 'No app has registered itself.' : 'Every app here registered itself.'}
        </p>
      )}
      {shown !== null && shown.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Name</th>
                <th scope="col">Client id</th>
                <th scope="col">Type</th>
                <th scope="col">Redirect URIs</th>
                <th scope="col">Scopes</th>
                <th scope="col">Grant types</th>
                <th scope="col">Created</th>
                <th scope="col">
                  <span className="visually-hidden">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {shown.map((app) => (
                <tr key={app.id}>
                  <th scope="row">{app.name}</th>
                  <td>
                    <code>{app.id}</code>
                  </td>
                  <td>
                    {app.type}
                    {app.agent && <span className="badge">AI agent</span>}
                    {app.dynamic && (
                      <span
                        className="badge risky"
                        title={app.registeredIp ? `Registered from ${app.registeredIp}` : undefined}
                      >
                        Self-registered
                      </span>
                    )}
                    {!app.requirePkce && <span className="badge off">PKCE optional</span>}
                  </td>
                  <td>
                    {/* Plain text on purpose: a redirect URI is never a link in the console. */}
                    <ul className="plain-list">
                      {app.redirectUris.map((uri) => (
                        <li key={uri} className="uri">
                          {uri}
                        </li>
                      ))}
                    </ul>
                  </td>
                  <td>{app.allowedScopes.join(' ')}</td>
                  <td>{app.grantTypes.join(', ')}</td>
                  <td>
                    <time dateTime={app.createdAt}>{new Date(app.createdAt).toLocaleDateString()}</time>
                  </td>
                  <td className="row-actions">
                    {app.agent ? (
                      // An agent's client is managed on the Agents page; the server refuses changes here too.
                      <Link className="button" to="/agents">
                        Agents page
                      </Link>
                    ) : (
                      <>
                        <Link className="button" to={`/apps/${encodeURIComponent(app.id)}/edit`}
                          aria-label={`Edit ${app.name}`}>
                          Edit
                        </Link>
                        <button type="button" className="button danger" aria-label={`Delete ${app.name}`}
                          onClick={() => setDeleting(app)}>
                          Delete
                        </button>
                      </>
                    )}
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
          confirmText={deleting.id}
          buttonLabel="Delete app"
          onConfirm={() => deleteClient(deleting.id)}
          onClose={() => setDeleting(null)}
          onDeleted={(outcome) => deleted(deleting, outcome)}
        >
          <p>
            The app <code>{deleting.id}</code> stops working at once. Its refresh tokens and the consents users gave it
            are deleted, so its users must log in again. This cannot be undone.
          </p>
        </ConfirmDeleteDialog>
      )}
    </section>
  )
}
