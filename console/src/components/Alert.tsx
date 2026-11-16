import type { ReactNode } from 'react'

export interface AlertMessage {
  tone: 'error' | 'success'
  text: string
}

/** One message box. Errors are announced at once by screen readers (role="alert"); other messages politely. */
export function Alert({ tone, children }: { tone: AlertMessage['tone']; children: ReactNode }) {
  return (
    <p className={`alert ${tone}`} role={tone === 'error' ? 'alert' : 'status'}>
      {children}
    </p>
  )
}
