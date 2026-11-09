import type { ReactNode } from 'react'

interface AlertProps {
  tone: 'error' | 'success'
  children: ReactNode
}

/** A message box. Errors are announced at once by screen readers (role="alert"); other messages politely. */
export function Alert({ tone, children }: AlertProps) {
  return (
    <p className={`message ${tone}`} role={tone === 'error' ? 'alert' : 'status'}>
      {children}
    </p>
  )
}
