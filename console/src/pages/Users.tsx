import { useState } from 'react'
import { messageOf } from '../api/client.ts'
import {
  deleteUser,
  disableUser,
  enableUser,
  PAGE_SIZE,
  resetTotp,
  searchUsers,
  type UserView,
} from '../api/users.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { ConfirmDeleteDialog } from '../components/ConfirmDeleteDialog.tsx'
import { EmailSearch } from '../components/EmailSearch.tsx'
import { Pager } from '../components/Pager.tsx'
import { RoleDialog, RoleTable } from '../components/Roles.tsx'
import { ScrollArea } from '../components/ScrollArea.tsx'
import { useMay, useMe } from '../lib/me.ts'
import { ROLE_TEXT } from '../lib/roles.ts'
import { useConfirm } from '../lib/useConfirm.tsx'
import { useLatest } from '../lib/useLatest.ts'
import { useListParams } from '../lib/useListParams.ts'

type Action = 'disable' | 'enable' | 'reset'

interface ActionText {
  run: (id: string) => Promise<void>
  title: string
  text: string
  yes: string
  danger: boolean
  done: string
}

const ACTIONS: Record<Action, ActionText> = {
  disable: {
    run: disableUser,
    title: 'Disable {email}?',
    text: 'They are logged out of every app and cannot log in until you enable the account again.',
    yes: 'Disable',
    danger: true,
    done: '{email} is disabled.',
  },
  enable: {
    run: enableUser,
    title: 'Enable {email}?',
    text: 'They can log in again.',
    yes: 'Enable',
    danger: false,
    done: '{email} is enabled.',
  },
  reset: {
    run: resetTotp,
    title: 'Turn off 2-step verification for {email}?',
    text: 'Only do this after checking who is asking, for example someone who lost their phone.',
    yes: 'Turn off 2-step',
    danger: true,
    done: '2-step verification is off for {email}. They can turn it on again from their account page.',
  },
}

/** Accounts: search, page through, disable / enable, reset 2-step verification, delete, and console roles (FR-09). */
export default function Users() {
  const me = useMe()
  const { params, page, update, goToPage } = useListParams()
  const search = params.get('search') ?? ''

  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [deleting, setDeleting] = useState<UserView | null>(null)
  const [changingRoles, setChangingRoles] = useState<UserView | null>(null)
  const [reloads, setReloads] = useState(0)
  const { ask, dialog } = useConfirm()
  const { result, loading } = useLatest(
    JSON.stringify([search, page, reloads]),
    (signal) => searchUsers(search, page, signal),
    (error) => setMessage({ tone: 'error', text: messageOf(error) }),
  )

  async function act(user: UserView, action: Action) {
    const { run, title, text, yes, danger, done } = ACTIONS[action]
    if (!(await ask({ title: title.replace('{email}', user.email), text, yes, danger }))) {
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

  function deleted(user: UserView, outcome: 'deleted' | 'gone') {
    setDeleting(null)
    setMessage({
      tone: 'success',
      text: outcome === 'deleted' ? `${user.email} was deleted.` : `${user.email} was already deleted.`,
    })
    setReloads((count) => count + 1)
  }

  function rolesChanged(user: UserView) {
    setChangingRoles(null)
    setMessage({ tone: 'success', text: `The roles of ${user.email} are changed. They apply at once.` })
    setReloads((count) => count + 1)
  }

  return (
    <section>
      <header className="page-header">
        <h1>Users</h1>
        <p className="muted">People who can log in to AgentPass.</p>
      </header>

      <div className="toolbar">
        <EmailSearch label="Search by email" value={search} onSearch={(email) => update({ search: email })} />
        {result && (
          <span className="muted" aria-live="polite">
            {result.total === 1 ? '1 account' : `${result.total} accounts`}
          </span>
        )}
      </div>

      {message && <Alert tone={message.tone}>{message.text}</Alert>}

      <ScrollArea label="Users" busy={loading}>
        <table>
          <thead>
            <tr>
              <th scope="col">Email</th>
              <th scope="col">Since</th>
              <th scope="col">Roles</th>
              <th scope="col">2-step</th>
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
                onRoles={() => {
                  setMessage(null)
                  setChangingRoles(user)
                }}
                onDelete={() => {
                  setMessage(null)
                  setDeleting(user)
                }}
              />
            ))}
            {result && result.items.length === 0 && (
              <tr>
                <td colSpan={6} className="muted">
                  {search ? 'No account matches this search.' : 'No accounts yet.'}
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </ScrollArea>

      {result && <Pager page={page} pageSize={PAGE_SIZE} total={result.total} onPage={goToPage} />}

      <RoleTable />

      {dialog}
      {changingRoles && (
        <RoleDialog
          user={changingRoles}
          onClose={() => setChangingRoles(null)}
          onChanged={() => rolesChanged(changingRoles)}
        />
      )}
      {deleting && (
        <ConfirmDeleteDialog
          title={`Delete ${deleting.email}?`}
          confirmText={deleting.email}
          buttonLabel="Delete account"
          onConfirm={() => deleteUser(deleting.id)}
          onClose={() => setDeleting(null)}
          onDeleted={(outcome) => deleted(deleting, outcome)}
        >
          <p>
            The account, its passkeys and everything it allowed apps and agents to do are removed for good. The audit
            log keeps what the account did. To only stop someone logging in, use Disable instead.
          </p>
        </ConfirmDeleteDialog>
      )}
    </section>
  )
}

interface UserRowProps {
  user: UserView
  isMe: boolean
  busy: boolean
  onAction: (action: Action) => void
  onRoles: () => void
  onDelete: () => void
}

function UserRow({ user, isMe, busy, onAction, onRoles, onDelete }: UserRowProps) {
  const may = useMay()
  return (
    <tr>
      <th scope="row" className="email">
        {user.email}
      </th>
      <td>
        <time dateTime={user.createdAt}>{new Date(user.createdAt).toLocaleDateString()}</time>
        <span className="second-line">{user.emailVerified ? 'Email verified' : 'Email not verified'}</span>
      </td>
      <td>
        {user.roles.map((role) => (
          <span key={role} className="badge">
            {ROLE_TEXT[role].name}
          </span>
        ))}
      </td>
      <td>
        {user.totpEnabled ? 'On' : 'Off'}
        <span className="second-line">{user.passkeyCount === 1 ? '1 passkey' : `${user.passkeyCount} passkeys`}</span>
      </td>
      <td>
        <span className={`badge ${user.disabled ? 'off' : 'on'}`}>{user.disabled ? 'Disabled' : 'Active'}</span>
      </td>
      <td className="row-actions">
        {isMe ? (
          <span className="muted">You</span>
        ) : (
          <>
            {may('roles:manage') && (
              <button type="button" className="button" disabled={busy}
                aria-label={`Change the roles of ${user.email}`} onClick={onRoles}>
                Roles
              </button>
            )}
            {may('users:manage') && (
              <UserActions user={user} busy={busy} onAction={onAction} onDelete={onDelete} />
            )}
          </>
        )}
      </td>
    </tr>
  )
}

function UserActions({ user, busy, onAction, onDelete }: Omit<UserRowProps, 'isMe' | 'onRoles'>) {
  return (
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
      <button type="button" className="button danger" disabled={busy}
        aria-label={`Delete ${user.email}`} onClick={onDelete}>
        Delete
      </button>
    </>
  )
}
