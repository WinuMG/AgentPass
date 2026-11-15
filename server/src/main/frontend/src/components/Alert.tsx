import type { ReactNode } from 'react'
import { AlertCircleIcon, CheckCircleIcon } from './icons.tsx'

interface AlertProps {
  tone: 'error' | 'success'
  children: ReactNode
}

/** A message box. Errors are announced at once by screen readers (role="alert"); other messages politely. */
export function Alert({ tone, children }: AlertProps) {
  return (
    <p className={`message ${tone}`} role={tone === 'error' ? 'alert' : 'status'}>
      {tone === 'error' ? <AlertCircleIcon className="message-icon" /> : <CheckCircleIcon className="message-icon" />}
      <span>{children}</span>
    </p>
  )
}
