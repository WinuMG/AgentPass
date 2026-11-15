import type { ReactNode } from 'react'
import { BotIcon, FingerprintIcon, LogoMark, ShieldCheckIcon } from './icons.tsx'

interface AuthLayoutProps {
  /** Page heading; also used for the browser tab title unless `tabTitle` is given. */
  title: string
  /** Browser tab title, when it should differ from the heading. */
  tabTitle?: string
  /** A short line under the heading. */
  subtitle?: string
  children: ReactNode
}

const FEATURES = [
  {
    icon: <FingerprintIcon />,
    title: 'Passwordless with passkeys',
    text: 'Sign in with your fingerprint, face or device PIN.',
  },
  {
    icon: <ShieldCheckIcon />,
    title: 'Built on open standards',
    text: 'OAuth 2.1 with PKCE and OpenID Connect.',
  },
  {
    icon: <BotIcon />,
    title: 'Ready for AI agents',
    text: 'Scoped, short-lived, revocable tokens for every app.',
  },
]

/** The page shell used by every user page: a brand panel on wide screens and the page card. */
export function AuthLayout({ title, tabTitle, subtitle, children }: AuthLayoutProps) {
  return (
    <div className="shell">
      <aside className="showcase">
        <div className="showcase-brand">
          <LogoMark className="on-dark" />
          <span>AgentPass</span>
        </div>

        <div className="showcase-body">
          <p className="showcase-title">Secure sign-in for people and their AI agents.</p>
          <p className="showcase-lead">
            One identity layer for your apps, with passkeys, short-lived tokens and clear control over what every
            app and agent can access.
          </p>
          <ul className="features">
            {FEATURES.map((feature) => (
              <li key={feature.title}>
                <span className="feature-icon">{feature.icon}</span>
                <span>
                  <strong>{feature.title}</strong>
                  <span className="feature-text">{feature.text}</span>
                </span>
              </li>
            ))}
          </ul>
        </div>

        <p className="showcase-foot">OAuth 2.1 · OpenID Connect · WebAuthn</p>
      </aside>

      <main className="panel">
        <div className="card">
          {/* React 19 moves <title> into the document head */}
          <title>{`${tabTitle ?? title} · AgentPass`}</title>
          <div className="brand">
            <LogoMark />
            <span>AgentPass</span>
          </div>
          <header className="card-head">
            <h1>{title}</h1>
            {subtitle !== undefined && <p className="subtitle">{subtitle}</p>}
          </header>
          {children}
        </div>
        <p className="secured">
          <ShieldCheckIcon width="16" height="16" />
          Secured by AgentPass
        </p>
      </main>
    </div>
  )
}
