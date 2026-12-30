import { useRef, useState, type ReactNode } from 'react'
import { Dialog } from '../components/Dialog.tsx'

export interface Question {
  title: string
  /** What happens then, in plain words. */
  text: string
  /** The button that does it, for example "Suspend". */
  yes: string
  /** The safe button; it has the focus. */
  no?: string
  /** It takes something away: a red button. */
  danger?: boolean
}

/**
 * "Are you sure?": `if (!(await ask({ ... }))) return`. Put `dialog` somewhere in the page. Escape and the safe button
 * both mean no.
 */
export function useConfirm(): { ask: (question: Question) => Promise<boolean>; dialog: ReactNode } {
  const [open, setOpen] = useState<{ question: Question; answer: (yes: boolean) => void } | null>(null)
  const safe = useRef<HTMLButtonElement>(null)

  const ask = (question: Question) =>
    new Promise<boolean>((resolve) => {
      setOpen({
        question,
        answer: (yes) => {
          setOpen(null)
          resolve(yes)
        },
      })
    })

  const dialog = open && (
    <Dialog
      title={open.question.title}
      first={safe}
      onClose={() => open.answer(false)}
      actions={
        <>
          <button
            type="button"
            className={`button ${open.question.danger ? 'danger-fill' : 'primary'}`}
            onClick={() => open.answer(true)}
          >
            {open.question.yes}
          </button>
          <button type="button" className="button" ref={safe} onClick={() => open.answer(false)}>
            {open.question.no ?? 'Cancel'}
          </button>
        </>
      }
    >
      <p>{open.question.text}</p>
    </Dialog>
  )
  return { ask, dialog }
}
