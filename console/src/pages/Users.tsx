import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { messageOf } from '../api/client.ts'
import {
  disableUser,
  enableUser,
  PAGE_SIZE,
  resetTotp,
  searchUsers,
  type Page,
  type UserView,
} from '../api/users.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'

export const SEARCH_DELAY_MS = 300

type Action = 'disable' | 'enable' | 'reset'

const ACTIONS: Record<Action, { run: (id: string) => Promise<void>; question: string; done: string }> = {
  disable: {
    run: disableUser,
    question: 'Disable {email}? They are logged out of every app and cannot log in until enabled again.',
    done: '{email} is disabled.',
  },
  enable: { run: enableUser, question: 'Enable {email}? They can log in again.', done: '{email} is enabled.' },
  reset: {
    run: resetTotp,
    question: 'Turn off 2-step verification for {email}? Only do this after checking who is asking (lost phone).',
    done: '2-step verification is off for {email}. They can turn it on again from their account page.',
  },
}

function pageFrom(params: URLSearchParams): number {
  const page = Number.parseInt(params.get('page') ?? '', 10)
  return Number.isSafeInteger(page) && page > 0 ? page : 0
}

/** Accounts: search, page through, disable / enable, and reset 2-step verification (FR-09). */
export default function Users({ me }: { me: UserView }) {
  const [params, setParams] = useSearchParams()
  const search = params.get('search') ?? ''
  const page = pageFrom(params)

  const [input, setInput] = useState(search)
  // The last answer and the request it belongs to; "loading" is simply "not the answer to this request yet".
  const [loaded, setLoaded] = useState<{ key: string; result: Page<UserView> | null } | null>(null)
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [reloads, setReloads] = useState(0)
  const requestKey = JSON.stringify([search, page, reloads])
  const result = loaded?.result ?? null
  const loading = loaded?.key !== requestKey

  // Typing changes the URL (?search=) only after a short pause; the URL drives the request.
  useEffect(() => {
    const wanted = input.trim()
    if (wanted === search) {
      return undefined
    }
    const timer = window.setTimeout(() => {
      setParams(
        (current) => {
          const next = new URLSearchParams(current)
          if (wanted) {
            next.set('search', wanted)
          } else {
            next.delete('search')
          }
          next.delete('page')
          return next
        },
        { replace: true },
      )
    }, SEARCH_DELAY_MS)
    return () => window.clearTimeout(timer)
  }, [input, search, setParams])

  // A newer search cancels the older request, so an old answer never replaces a newer one.
  useEffect(() => {
    const controller = new AbortController()
    searchUsers(search, page, controller.signal)
      .then((found) => {
        if (!controller.signal.aborted) {
          setLoaded({ key: requestKey, result: found })
        }
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setMessage({ tone: 'error', text: messageOf(error) })
          setLoaded((previous) => ({ key: requestKey, result: previous?.result ?? null }))
        }
      })
    return () => controller.abort()
  }, [search, page, requestKey])

  function goToPage(next: number) {
    setParams((current) => {
      const updated = new URLSearchParams(current)
      if (next > 0) {
        updated.set('page', String(next))
      } else {
        updated.delete('page')
      }
      return updated
    })
  }

  async function act(user: UserView, action: Action) {
    const { run, question, done } = ACTIONS[action]
    if (!window.confirm(question.replace('{email}', user.email))) {
      return
    }
    setBusyId(user.id)
    setMessage(null)
    try {
      await run(user.id)
      setMessage({ tone: 'success', text: done.replace('{email}', user.email) })
      setReloads((count) => count + 1)
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setBusyId(null)
    }
  }

  const pages = result ? Math.max(1, Math.ceil(result.total / PAGE_SIZE)) : 1

  return (
    <section>
      <header className="page-header">
        <h1>Users</h1>
        <p className="muted">People who can log in to AgentPass.</p>
      </header>

      <div className="toolbar">
        <label className="search">
          <span>Search by email</span>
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
        {result && (
          <span className="muted" aria-live="polite">
            {result.total === 1 ? '1 account' : `${result.total} accounts`}
          </span>
        )}
      </div>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      <div className="table-wrap" aria-busy={loading}>
        <table>
          <thead>
            <tr>
              <th scope="col">Email</th>
              <th scope="col">Verified</th>
              <th scope="col">Created</th>
              <th scope="col">Admin</th>
              <th scope="col">2-step</th>
              <th scope="col">Passkeys</th>
              <th scope="col">Status</th>
              <th scope="col">
                <span className="visually-hidden">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {result?.items.map((user) => (
              <UserRow
                key={user.id}
                user={user}
                isMe={user.id === me.id}
                busy={busyId !== null}
                onAction={(action) => void act(user, action)}
              />
            ))}
            {result && result.items.length === 0 && (
              <tr>
                <td colSpan={8} className="muted">
                  {search ? 'No account matches this search.' : 'No accounts yet.'}
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      {result && pages > 1 && (
        <nav className="pager" aria-label="Pages">
          <button type="button" className="button" disabled={page === 0} onClick={() => goToPage(page - 1)}>
            Previous
          </button>
          <span>
            Page {Math.min(page + 1, pages)} of {pages}
          </span>
          <button type="button" className="button" disabled={page + 1 >= pages} onClick={() => goToPage(page + 1)}>
            Next
          </button>
        </nav>
      )}
    </section>
  )
}

interface UserRowProps {
  user: UserView
  isMe: boolean
  busy: boolean
  onAction: (action: Action) => void
}

function UserRow({ user, isMe, busy, onAction }: UserRowProps) {
  return (
    <tr>
      <th scope="row" className="email">
        {user.email}
      </th>
      <td>{user.emailVerified ? 'Yes' : 'No'}</td>
      <td>
        <time dateTime={user.createdAt}>{new Date(user.createdAt).toLocaleDateString()}</time>
      </td>
      <td>{user.admin ? 'Admin' : ''}</td>
      <td>{user.totpEnabled ? 'On' : 'Off'}</td>
      <td>{user.passkeyCount}</td>
      <td>
        <span className={`badge ${user.disabled ? 'off' : 'on'}`}>{user.disabled ? 'Disabled' : 'Active'}</span>
      </td>
      <td className="row-actions">
        {isMe ? (
          <span className="muted">You</span>
        ) : (
          <>
            {user.disabled ? (
              <button type="button" className="button" disabled={busy}
                aria-label={`Enable ${user.email}`} onClick={() => onAction('enable')}>
                Enable
              </button>
            ) : (
              <button type="button" className="button danger" disabled={busy}
                aria-label={`Disable ${user.email}`} onClick={() => onAction('disable')}>
                Disable
              </button>
            )}
            {user.totpEnabled && (
              <button type="button" className="button" disabled={busy}
                aria-label={`Reset 2-step for ${user.email}`} onClick={() => onAction('reset')}>
                Reset 2-step
              </button>
            )}
          </>
        )}
      </td>
    </tr>
  )
}
