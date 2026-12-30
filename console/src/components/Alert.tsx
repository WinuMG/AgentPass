import type { ReactNode } from 'react'
import { AlertCircleIcon, CheckCircleIcon } from './icons.tsx'

export interface AlertMessage {
  tone: 'error' | 'success'
  text: string
}

interface AlertProps {
  tone: AlertMessage['tone']
  children: ReactNode
  /** For something that could not be loaded: a "Try again" button. */
  onRetry?: () => void
}

/** One message box. Errors are announced at once by screen readers (role="alert"); other messages politely. */
export function Alert({ tone, children, onRetry }: AlertProps) {
  return (
    <div className={`alert ${tone}`}>
      {tone === 'error' ? <AlertCircleIcon /> : <CheckCircleIcon />}
      <p role={tone === 'error' ? 'alert' : 'status'}>{children}</p>
      {onRetry && (
        <button type="button" className="button" onClick={onRetry}>
          Try again
        </button>
      )}
    </div>
  )
}
