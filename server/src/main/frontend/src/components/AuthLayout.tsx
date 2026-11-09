import type { ReactNode } from 'react'

interface AuthLayoutProps {
  /** Page heading; also used for the browser tab title. */
  title: string
  children: ReactNode
}

/** The centred card used by every user page. */
export function AuthLayout({ title, children }: AuthLayoutProps) {
  return (
    <main className="card">
      {/* React 19 moves <title> into the document head */}
      <title>{`${title} · AgentPass`}</title>
      <p className="brand">AgentPass</p>
      <h1>{title}</h1>
      {children}
    </main>
  )
}
