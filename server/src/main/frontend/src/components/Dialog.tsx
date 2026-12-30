import { useEffect, useId, useRef, type ReactNode, type RefObject } from 'react'

interface DialogProps {
  title: string
  children: ReactNode
  /** The buttons. */
  actions: ReactNode
  /** Gets the focus when the dialog opens: the safe choice, or the first field. */
  first: RefObject<HTMLElement | null>
  /** Escape was pressed. */
  onClose: () => void
  /** While something runs, Escape does nothing. */
  busy?: boolean
}

/**
 * A native modal dialog: the page behind it cannot be reached, Escape closes it, and the focus goes back to where it
 * was. The one who shows it takes it away again in onClose.
 */
export function Dialog({ title, children, actions, first, onClose, busy = false }: DialogProps) {
  const ids = useId()
  const dialog = useRef<HTMLDialogElement>(null)

  useEffect(() => {
    const element = dialog.current
    const before = document.activeElement
    element?.showModal()
    first.current?.focus()
    return () => {
      element?.close()
      if (before instanceof HTMLElement && before.isConnected) {
        before.focus()
      }
    }
  }, [first])

  return (
    <dialog
      ref={dialog}
      className="dialog"
      aria-labelledby={`${ids}-title`}
      aria-describedby={`${ids}-text`}
      onCancel={(event) => {
        event.preventDefault()
        if (!busy) {
          onClose()
        }
      }}
    >
      <h2 id={`${ids}-title`}>{title}</h2>
      <div id={`${ids}-text`}>{children}</div>
      <div className="actions">{actions}</div>
    </dialog>
  )
}
