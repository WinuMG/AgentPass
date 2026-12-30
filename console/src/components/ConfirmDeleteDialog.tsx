import { useId, useRef, useState, type ReactNode } from 'react'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from './Alert.tsx'
import { Dialog } from './Dialog.tsx'

interface ConfirmDeleteDialogProps {
  /** For example "Delete Demo app?". */
  title: string
  /** What happens, in plain words. */
  children: ReactNode
  /** What the admin must type to unlock the button (the client id). */
  confirmText: string
  /** For example "Delete app". */
  buttonLabel: string
  /** Does the delete; throws an ApiError when the server refuses. */
  onConfirm: () => Promise<void>
  onClose: () => void
  /** "gone": someone else deleted it first (404). */
  onDeleted: (outcome: 'deleted' | 'gone') => void
}

/**
 * "Are you sure?" for something that cannot be undone. The admin types the id to unlock the button. Escape cancels
 * (not while deleting).
 */
export function ConfirmDeleteDialog(props: ConfirmDeleteDialogProps) {
  const { title, children, confirmText, buttonLabel, onConfirm, onClose, onDeleted } = props
  const ids = useId()
  const field = useRef<HTMLInputElement>(null)
  const [typed, setTyped] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function remove() {
    if (busy || typed !== confirmText) {
      return
    }
    setBusy(true)
    setError(null)
    try {
      await onConfirm()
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
    <Dialog
      title={title}
      first={field}
      busy={busy}
      onClose={onClose}
      actions={
        <>
          <button
            type="button"
            className="button danger-fill"
            disabled={busy || typed !== confirmText}
            onClick={() => void remove()}
          >
            {busy ? 'Deleting…' : buttonLabel}
          </button>
          <button type="button" className="button" disabled={busy} onClick={onClose}>
            Cancel
          </button>
        </>
      }
    >
      {children}
      <div className="field">
        <label htmlFor={`${ids}-confirm`}>
          Type <code>{confirmText}</code> to confirm
        </label>
        <input
          id={`${ids}-confirm`}
          ref={field}
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
          autoComplete="off"
          spellCheck={false}
        />
      </div>
      {error && <Alert tone="error">{error}</Alert>}
    </Dialog>
  )
}
