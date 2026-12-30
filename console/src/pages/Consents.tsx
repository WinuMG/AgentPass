import { useState } from 'react'
import { messageOf } from '../api/client.ts'
import { CONSENT_PAGE_SIZE, listConsents, revokeConsent, type ConsentView } from '../api/consents.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { EmailSearch } from '../components/EmailSearch.tsx'
import { Pager } from '../components/Pager.tsx'
import { ScrollArea } from '../components/ScrollArea.tsx'
import { useConfirm } from '../lib/useConfirm.tsx'
import { useMay } from '../lib/me.ts'
import { useLatest } from '../lib/useLatest.ts'
import { useListParams } from '../lib/useListParams.ts'

const STATUS_TEXT: Record<ConsentView['status'], string> = {
  active: 'Active',
  revoked: 'Revoked',
  expired: 'Ended',
}
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

/** What each user allowed each agent to do, and revoking it (FR-11). */
export default function Consents() {
  const manage = useMay()('consents:manage')
  const { params, page, update, goToPage } = useListParams()
  const search = params.get('search') ?? ''
  const status = params.get('status') === 'all' ? 'all' : 'active'

  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [reloads, setReloads] = useState(0)
  const { ask, dialog } = useConfirm()
  const { result, loading } = useLatest(
    JSON.stringify([search, status, page, reloads]),
    (signal) => listConsents(status, search, page, signal),
    (error) => setMessage({ tone: 'error', text: messageOf(error) }),
  )

  async function revoke(consent: ConsentView) {
    const question = {
      title: `Revoke what ${consent.userEmail} allowed ${consent.agentName}?`,
      text: 'It stops at once. The user can allow it again later.',
      yes: 'Revoke',
      danger: true,
    }
    if (busyId !== null || !(await ask(question))) {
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

  return (
    <section>
      <header className="page-header">
        <h1>Consents</h1>
        <p className="muted">What each user allowed each AI agent to do, and until when.</p>
      </header>

      <div className="toolbar">
        <EmailSearch label="Search by user email" value={search} onSearch={(email) => update({ search: email })} />
        <fieldset className="segmented">
          <legend className="visually-hidden">Show</legend>
          <label className="check">
            <input type="radio" name="status" checked={status === 'active'}
              onChange={() => update({ status: null })} />
            <span>In force</span>
          </label>
          <label className="check">
            <input type="radio" name="status" checked={status === 'all'}
              onChange={() => update({ status: 'all' })} />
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

      <ScrollArea label="Consents" busy={loading}>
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
                  {manage && consent.status === 'active' && (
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
      </ScrollArea>

      {dialog}
      {result && <Pager page={page} pageSize={CONSENT_PAGE_SIZE} total={result.total} onPage={goToPage} />}
    </section>
  )
}
