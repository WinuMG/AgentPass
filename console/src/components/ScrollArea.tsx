import type { ReactNode } from 'react'

interface ScrollAreaProps {
  /** What is inside, for screen readers. */
  label: string
  /** An answer to a new search is on its way: the old rows fade. */
  busy?: boolean
  children: ReactNode
}

/** Around a wide table: on a phone it scrolls sideways, also with the keyboard when it holds no button or link. */
export function ScrollArea({ label, busy, children }: ScrollAreaProps) {
  return (
    // oxlint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- something that scrolls must take the focus
    <section className="table-wrap" aria-label={label} aria-busy={busy} tabIndex={0}>
      {children}
    </section>
  )
}
