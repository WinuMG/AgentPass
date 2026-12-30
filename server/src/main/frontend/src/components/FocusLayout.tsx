import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { LogoMark } from './icons.tsx'

interface FocusLayoutProps {
  /** The browser tab. */
  tabTitle: string
  /** Where "back" goes. */
  back: { to: string; label: string }
  children: ReactNode
}

/** One question and nothing else: no menu and no picture beside it. For the page where a person approves something. */
export function FocusLayout({ tabTitle, back, children }: FocusLayoutProps) {
  return (
    <div className="focus">
      <title>{`${tabTitle} · AgentPass`}</title>
      <header className="focus-top">
        <Link to={back.to} className="back">
          ← {back.label}
        </Link>
        <LogoMark />
      </header>
      <main className="focus-main">{children}</main>
    </div>
  )
}
