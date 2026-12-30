import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { Link, NavLink } from 'react-router'
import { messageOf } from '../api/client.ts'
import { logout } from '../api/session.ts'
import type { UserView } from '../api/users.ts'
import { ACCOUNT_URL, LOGGED_OUT_URL } from '../lib/agentpass.ts'
import { leaveFor } from '../navigation.ts'
import { Alert } from './Alert.tsx'
import {
  AppIcon,
  BotIcon,
  CloseIcon,
  HomeIcon,
  ListIcon,
  LogOutIcon,
  LogoMark,
  MenuIcon,
  ShieldCheckIcon,
  UserIcon,
  UsersIcon,
} from './icons.tsx'

const PAGES = [
  { path: '/', title: 'Overview', icon: <HomeIcon /> },
  { path: '/users', title: 'Users', icon: <UsersIcon /> },
  { path: '/apps', title: 'Apps', icon: <AppIcon /> },
  { path: '/agents', title: 'Agents', icon: <BotIcon /> },
  { path: '/consents', title: 'Permissions given', icon: <ShieldCheckIcon /> },
  { path: '/audit', title: 'Audit log', icon: <ListIcon /> },
]

/** Around every page of the console: the menu, who is logged in, and the way out. On a phone the menu folds away. */
export function Frame({ me, children }: { me: UserView; children: ReactNode }) {
  const menuId = useId()
  const [open, setOpen] = useState(false)
  const [leaving, setLeaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const toggle = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) {
      return undefined
    }
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setOpen(false)
        toggle.current?.focus()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [open])

  async function leave() {
    setLeaving(true)
    setError(null)
    try {
      await logout()
      leaveFor(LOGGED_OUT_URL)
    } catch (failure) {
      setError(messageOf(failure))
      setLeaving(false)
    }
  }

  return (
    <div className="layout">
      <a className="skip" href="#content">
        Skip to the page
      </a>
      <div className={open ? 'sidebar open' : 'sidebar'}>
        <div className="sidebar-top">
          <Link to="/" className="brand" aria-label="AgentPass console, overview" onClick={() => setOpen(false)}>
            <LogoMark />
            <span>AgentPass</span>
          </Link>
          <button
            ref={toggle}
            type="button"
            className="button icon-only menu-toggle"
            aria-label={open ? 'Close the menu' : 'Open the menu'}
            aria-expanded={open}
            aria-controls={menuId}
            onClick={() => setOpen(!open)}
          >
            {open ? <CloseIcon /> : <MenuIcon />}
          </button>
        </div>
        <div className="sidebar-menu" id={menuId}>
          <nav aria-label="Console">
            {PAGES.map((page) => (
              <NavLink key={page.path} to={page.path} end={page.path === '/'} onClick={() => setOpen(false)}>
                {page.icon}
                {page.title}
              </NavLink>
            ))}
          </nav>
          <div className="who">
            <p>
              <span className="muted">Logged in as</span>
              <strong>{me.email}</strong>
            </p>
            <a href={ACCOUNT_URL}>
              <UserIcon />
              Your account
            </a>
            <button type="button" onClick={() => void leave()} disabled={leaving}>
              <LogOutIcon />
              {leaving ? 'Logging out…' : 'Log out'}
            </button>
          </div>
        </div>
      </div>
      <main className="content" id="content" tabIndex={-1}>
        {error && <Alert tone="error">{error}</Alert>}
        {children}
      </main>
    </div>
  )
}
