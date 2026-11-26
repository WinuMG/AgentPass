import { useCallback, useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { messageOf } from '../api/client.ts'
import { CONSENT_PAGE_SIZE, listConsents, revokeConsent, type ConsentView } from '../api/consents.ts'
import type { Page } from '../api/users.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'

const SEARCH_DELAY_MS = 300
const STATUS_TEXT: Record<ConsentView['status'], string> = {
  active: 'Active',
  revoked: 'Revoked',
  expired: 'Ended',
}
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

/** What each user allowed each agent to do, and revoking it (FR-11). */
export default function Consents() {
  const [params, setParams] = useSearchParams()
  const search = params.get('search') ?? ''
  const status = params.get('status') === 'all' ? 'all' : 'active'
  const page = Math.max(0, Number.parseInt(params.get('page') ?? '0', 10) || 0)

  const [input, setInput] = useState(search)
  const [loaded, setLoaded] = useState<{ key: string; result: Page<ConsentView> | null } | null>(null)
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [reloads, setReloads] = useState(0)
  const requestKey = JSON.stringify([search, status, page, reloads])
  const result = loaded?.result ?? null
  const loading = loaded?.key !== requestKey

  const update = useCallback(
    (changes: Record<string, string | null>) =>
      setParams(
        (current) => {
          const next = new URLSearchParams(current)
          for (const [name, value] of Object.entries(changes)) {
            if (value) {
              next.set(name, value)
            } else {
              next.delete(name)
            }
          }
          return next
        },
        { replace: true },
      ),
    [setParams],
  )

  // Typing changes ?search= only after a short pause; the URL drives the request.
  useEffect(() => {
    const wanted = input.trim()
    if (wanted === search) {
      return undefined
    }
    const timer = window.setTimeout(() => update({ search: wanted || null, page: null }), SEARCH_DELAY_MS)
    return () => window.clearTimeout(timer)
  }, [input, search, update])

  // A newer request cancels the older one, so an old answer never replaces a newer one.
  useEffect(() => {
    const controller = new AbortController()
    listConsents(status, search, page, controller.signal)
      .then((found) => !controller.signal.aborted && setLoaded({ key: requestKey, result: found }))
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setMessage({ tone: 'error', text: messageOf(error) })
          setLoaded((previous) => ({ key: requestKey, result: previous?.result ?? null }))
        }
      })
    return () => controller.abort()
  }, [search, status, page, requestKey])

  async function revoke(consent: ConsentView) {
    const question =
      `Revoke what ${consent.userEmail} allowed ${consent.agentName}? It stops at once; ` +
      'the user can allow it again later.'
    if (busyId !== null || !window.confirm(question)) {
      return
    }
    setBusyId(consent.id)
    setMessage(null)
    try {
      await revokeConsent(consent.id)
      setMessage({ tone: 'success', text: `${consent.agentName} can no longer act for ${consent.userEmail}.` })
      setReloads((count) => count + 1)
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setBusyId(null)
    }
  }

  const pages = result ? Math.max(1, Math.ceil(result.total / CONSENT_PAGE_SIZE)) : 1

  return (
    <section>
      <header className="page-header">
        <h1>Consents</h1>
        <p className="muted">What each user allowed each AI agent to do, and until when.</p>
      </header>

      <div className="toolbar">
        <label className="search">
          <span>Search by user email</span>
          <input
            type="search"
            value={input}
            onChange={(event) => setInput(event.target.value)}
            placeholder="name@example.com"
            autoComplete="off"
            spellCheck={false}
            maxLength={320}
          />
        </label>
        <fieldset className="segmented">
          <legend className="visually-hidden">Show</legend>
          <label className="check">
            <input type="radio" name="status" checked={status === 'active'}
              onChange={() => update({ status: null, page: null })} />
            <span>In force</span>
          </label>
          <label className="check">
            <input type="radio" name="status" checked={status === 'all'}
              onChange={() => update({ status: 'all', page: null })} />
            <span>All</span>
          </label>
        </fieldset>
        {result && (
          <span className="muted" aria-live="polite">
            {result.total === 1 ? '1 consent' : `${result.total} consents`}
          </span>
        )}
      </div>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      <div className="table-wrap" aria-busy={loading}>
        <table>
          <thead>
            <tr>
              <th scope="col">User</th>
              <th scope="col">Agent</th>
              <th scope="col">Scopes</th>
              <th scope="col">Allowed</th>
              <th scope="col">Ends</th>
              <th scope="col">Status</th>
              <th scope="col">
                <span className="visually-hidden">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {result?.items.map((consent) => (
              <tr key={consent.id}>
                <th scope="row" className="email">
                  {consent.userEmail}
                </th>
                <td>
                  {consent.agentName} <code className="muted">{consent.agentClientId}</code>
                </td>
                <td className="wrap">{consent.scopes.join(' ')}</td>
                <td>
                  <time dateTime={consent.createdAt}>{dateTime.format(new Date(consent.createdAt))}</time>
                </td>
                <td>
                  <time dateTime={consent.expiresAt}>{dateTime.format(new Date(consent.expiresAt))}</time>
                </td>
                <td>
                  <span className={`badge ${consent.status === 'active' ? 'on' : 'off'}`}>
                    {STATUS_TEXT[consent.status]}
                  </span>
                </td>
                <td className="row-actions">
                  {consent.status === 'active' && (
                    <button type="button" className="button danger" disabled={busyId !== null}
                      aria-label={`Revoke ${consent.agentName} for ${consent.userEmail}`}
                      onClick={() => void revoke(consent)}>
                      Revoke
                    </button>
                  )}
                </td>
              </tr>
            ))}
            {result && result.items.length === 0 && (
              <tr>
                <td colSpan={7} className="muted">
                  {search ? 'No consent matches this search.' : 'No agent may act for anyone right now.'}
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      {result && pages > 1 && (
        <nav className="pager" aria-label="Pages">
          <button type="button" className="button" disabled={page === 0}
            onClick={() => update({ page: page - 1 > 0 ? String(page - 1) : null })}>
            Previous
          </button>
          <span>
            Page {Math.min(page + 1, pages)} of {pages}
          </span>
          <button type="button" className="button" disabled={page + 1 >= pages}
            onClick={() => update({ page: String(page + 1) })}>
            Next
          </button>
        </nav>
      )}
    </section>
  )
}
