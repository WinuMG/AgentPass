import { useRef, useState } from 'react'
import { messageOf } from '../api/client.ts'
import { changeRoles, listRoles, type Permission, type Role, type RoleView, type UserView } from '../api/users.ts'
import { PERMISSION_TEXT, ROLE_TEXT, ROLES } from '../lib/roles.ts'
import { useLoad } from '../lib/useLoad.ts'
import { Alert } from './Alert.tsx'
import { Dialog } from './Dialog.tsx'
import { ScrollArea } from './ScrollArea.tsx'

interface RoleDialogProps {
  user: UserView
  onClose: () => void
  onChanged: () => void
}

/** Tick the roles one account should have. No role means: a normal user, who cannot open the console. */
export function RoleDialog({ user, onClose, onChanged }: RoleDialogProps) {
  const [chosen, setChosen] = useState<Role[]>(user.roles)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const first = useRef<HTMLInputElement>(null)

  async function save() {
    setBusy(true)
    setError(null)
    try {
      await changeRoles(user.id, ROLES.filter((role) => chosen.includes(role)))
      onChanged()
    } catch (failure) {
      setError(messageOf(failure))
      setBusy(false)
    }
  }

  return (
    <Dialog
      title={`Roles of ${user.email}`}
      first={first}
      onClose={onClose}
      busy={busy}
      actions={
        <>
          <button type="button" className="button primary" disabled={busy} onClick={() => void save()}>
            {busy ? 'Saving…' : 'Save roles'}
          </button>
          <button type="button" className="button" disabled={busy} onClick={onClose}>
            Cancel
          </button>
        </>
      }
    >
      <p>What this person may do in the console. Without a role they cannot open it.</p>
      {error && <Alert tone="error">{error}</Alert>}
      {ROLES.map((role, index) => (
        <label className="check" key={role}>
          <input
            type="checkbox"
            ref={index === 0 ? first : undefined}
            checked={chosen.includes(role)}
            onChange={(event) =>
              setChosen(event.target.checked ? [...chosen, role] : chosen.filter((other) => other !== role))
            }
          />
          <strong>{ROLE_TEXT[role].name}</strong>
          <span className="muted">— {ROLE_TEXT[role].text}</span>
        </label>
      ))}
    </Dialog>
  )
}

/** What each role may do, folded away; loaded from the server when it is opened, so it cannot be out of date. */
export function RoleTable() {
  const [open, setOpen] = useState(false)
  return (
    <details className="more-info" onToggle={(event) => setOpen(event.currentTarget.open)}>
      <summary>What each role may do</summary>
      {open && <Permissions />}
    </details>
  )
}

function Permissions() {
  const { result, error, retry } = useLoad(listRoles)
  if (error !== null) {
    return (
      <Alert tone="error">
        {error}{' '}
        <button type="button" className="button" onClick={retry}>
          Try again
        </button>
      </Alert>
    )
  }
  if (result === null) {
    return <p className="muted">Loading…</p>
  }
  const may = (role: RoleView, permission: Permission) => role.permissions.includes(permission)
  return (
    <ScrollArea label="What each role may do">
      <table>
        <thead>
          <tr>
            <th scope="col">May</th>
            {result.map((role) => (
              <th scope="col" key={role.role}>
                {ROLE_TEXT[role.role].name}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {(Object.keys(PERMISSION_TEXT) as Permission[]).map((permission) => (
            <tr key={permission}>
              <th scope="row">{PERMISSION_TEXT[permission]}</th>
              {result.map((role) => (
                <td key={role.role}>{may(role, permission) ? 'Yes' : <span className="muted">No</span>}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </ScrollArea>
  )
}
