import { useEffect, useId, useRef, useState } from 'react'
import { ApiError, messageOf } from '../api/client.ts'
import { deleteClient, type ClientView } from '../api/clients.ts'

interface DeleteAppDialogProps {
  app: ClientView
  onClose: () => void
  /** "gone": someone else deleted it first (404). */
  onDeleted: (outcome: 'deleted' | 'gone') => void
}

/**
 * "Are you sure?" for deleting an app. Deleting cannot be undone, so the admin types the client id to unlock the
 * button. A native modal dialog: focus stays inside, Escape cancels.
 */
export function DeleteAppDialog({ app, onClose, onDeleted }: DeleteAppDialogProps) {
  const ids = useId()
  const dialog = useRef<HTMLDialogElement>(null)
  const [typed, setTyped] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const element = dialog.current
    element?.showModal()
    return () => element?.close()
  }, [])

  async function remove() {
    if (busy || typed !== app.id) {
      return
    }
    setBusy(true)
    setError(null)
    try {
      await deleteClient(app.id)
      onDeleted('deleted')
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 404) {
        onDeleted('gone')
        return
      }
      setError(messageOf(failure))
      setBusy(false)
    }
  }

  return (
    <dialog
      ref={dialog}
      className="dialog"
      aria-labelledby={`${ids}-title`}
      aria-describedby={`${ids}-text`}
      onClose={onClose}
      onCancel={(event) => {
        if (busy) {
          event.preventDefault()
        }
      }}
    >
      <h2 id={`${ids}-title`}>Delete {app.name}?</h2>
      <div id={`${ids}-text`}>
        <p>
          The app <code>{app.id}</code> stops working at once. Its refresh tokens and the consents users gave it are
          deleted, so its users must log in again. This cannot be undone.
        </p>
      </div>
      <div className="field">
        <label htmlFor={`${ids}-confirm`}>
          Type <code>{app.id}</code> to confirm
        </label>
        <input
          id={`${ids}-confirm`}
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
          autoComplete="off"
          spellCheck={false}
        />
      </div>
      {error && (
        <p className="alert error" role="alert">
          {error}
        </p>
      )}
      <div className="actions">
        <button
          type="button"
          className="button danger"
          disabled={busy || typed !== app.id}
          onClick={() => void remove()}
        >
          {busy ? 'Deleting…' : 'Delete app'}
        </button>
        <button type="button" className="button" disabled={busy} onClick={() => dialog.current?.close()}>
          Cancel
        </button>
      </div>
    </dialog>
  )
}
