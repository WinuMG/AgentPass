import { useEffect, useEffectEvent, useId, useRef, type ReactNode } from 'react'
import { CloseIcon } from './icons.tsx'

interface DetailsPanelProps {
  title: string
  /** Changes when another row is shown: the focus then goes to the title again. */
  of: string | number
  onClose: () => void
  children: ReactNode
  actions?: ReactNode
}

/**
 * Everything about one row, at the side of the list (on a phone: over it). The focus goes in when it opens; Escape and
 * Close shut it, and the page puts the focus back.
 */
export function DetailsPanel({ title, of, onClose, children, actions }: DetailsPanelProps) {
  const id = useId()
  const heading = useRef<HTMLHeadingElement>(null)

  useEffect(() => heading.current?.focus(), [of])

  const onKey = useEffectEvent((event: globalThis.KeyboardEvent) => {
    // An open "Are you sure?" or menu takes Escape for itself.
    if (event.key === 'Escape' && !event.defaultPrevented && document.querySelector('dialog[open]') === null) {
      onClose()
    }
  })
  useEffect(() => {
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [])

  return (
    <aside className="details" aria-labelledby={id}>
      <div className="details-head">
        <h2 id={id} ref={heading} tabIndex={-1}>
          {title}
        </h2>
        <button type="button" className="button icon-only" aria-label="Close" onClick={onClose}>
          <CloseIcon />
        </button>
      </div>
      <div className="details-body">{children}</div>
      {actions && <div className="actions">{actions}</div>}
    </aside>
  )
}
