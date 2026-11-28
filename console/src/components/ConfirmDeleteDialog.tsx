import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { ApiError, messageOf } from '../api/client.ts'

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
 * "Are you sure?" for something that cannot be undone. The admin types the id to unlock the button. A native modal
 * dialog: focus stays inside, Escape cancels (not while deleting).
 */
export function ConfirmDeleteDialog(props: ConfirmDeleteDialogProps) {
  const { title, children, confirmText, buttonLabel, onConfirm, onClose, onDeleted } = props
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
      <h2 id={`${ids}-title`}>{title}</h2>
      <div id={`${ids}-text`}>{children}</div>
      <div className="field">
        <label htmlFor={`${ids}-confirm`}>
          Type <code>{confirmText}</code> to confirm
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
          disabled={busy || typed !== confirmText}
          onClick={() => void remove()}
        >
          {busy ? 'Deleting…' : buttonLabel}
        </button>
        <button type="button" className="button" disabled={busy} onClick={() => dialog.current?.close()}>
          Cancel
        </button>
      </div>
    </dialog>
  )
}
