import type { ReactNode } from 'react'

interface EmptyStateProps {
  icon: ReactNode
  title: string
  /** What this list is for, or what to do. */
  text: string
  /** The button or link that helps. */
  action?: ReactNode
}

/** What a page shows when there is nothing yet. */
export function EmptyState({ icon, title, text, action }: EmptyStateProps) {
  return (
    <div className="empty">
      <span className="empty-icon">{icon}</span>
      <p className="empty-title">{title}</p>
      <p className="muted">{text}</p>
      {action}
    </div>
  )
}
