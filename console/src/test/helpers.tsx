import { act, render, screen, within } from '@testing-library/react'
import userEvent, { type UserEvent } from '@testing-library/user-event'
import { useEffect } from 'react'
import { MemoryRouter, Route, Routes, useLocation, useNavigate, type NavigateFunction } from 'react-router'
import { expect, vi } from 'vitest'
import App from '../App.tsx'
import type { Me, Permission, UserView } from '../api/users.ts'

/** A JSON answer like the server sends. Problems use application/problem+json. */
export function jsonResponse(status: number, body?: unknown): Response {
  if (body === undefined) {
    return new Response(null, { status })
  }
  const type = status >= 400 ? 'application/problem+json' : 'application/json'
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': type } })
}

/** A fake fetch that answers each request with the next response, and records the calls. */
export function mockFetch(...responses: Response[]) {
  const fetchMock = vi.fn<typeof fetch>()
  for (const response of responses) {
    fetchMock.mockResolvedValueOnce(response)
  }
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

/** Pretends the server already gave the browser a CSRF cookie. */
export function giveCsrfCookie(token = 'csrf-token-1') {
  document.cookie = `XSRF-TOKEN=${token}; path=/`
}

/** An account as the Admin API returns it. */
export function account(overrides: Partial<UserView> = {}): UserView {
  return {
    id: '00000000-0000-0000-0000-000000000001',
    email: 'admin@example.com',
    emailVerified: true,
    createdAt: '2026-11-01T10:00:00Z',
    disabled: false,
    roles: ['ADMIN'],
    totpEnabled: true,
    passkeyCount: 1,
    ...overrides,
  }
}

const DEVELOPER_MAY: Permission[] = ['console:use', 'agents:read', 'agents:register']
const AUDITOR_MAY: Permission[] = [
  'console:use',
  'agents:read',
  'agents:read_any',
  'policies:read',
  'users:read',
  'apps:read',
  'consents:read',
  'keys:read',
  'audit:read',
]
const ADMIN_MAY: Permission[] = [
  ...AUDITOR_MAY,
  'agents:register',
  'agents:register_any',
  'agents:manage',
  'policies:manage',
  'users:manage',
  'roles:manage',
  'apps:manage',
  'consents:manage',
  'keys:manage',
]

/** What GET /admin/api/me answers, for each role. */
export function me(role: Me['roles'][number] = 'ADMIN'): Me {
  const permissions = { ADMIN: ADMIN_MAY, DEVELOPER: DEVELOPER_MAY, AUDITOR: AUDITOR_MAY }[role]
  return { id: account().id, email: account().email, roles: [role], permissions }
}

/** One request as the fake server sees it. */
export interface Call {
  method: string
  path: string
  url: URL
  init: RequestInit | undefined
  body: unknown
}

/**
 * A fake AgentPass: GET /admin/api/me is an administrator unless told otherwise; every other request goes to the handler.
 * Returns all calls so tests can check what was sent.
 */
export function fakeServer(handler: (call: Call) => Response | Promise<Response>, who: Me = me()) {
  const calls: Call[] = []
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const url = new URL(String(input), 'http://console.test')
    if (url.pathname === '/admin/api/me') {
      return jsonResponse(200, who)
    }
    const body = typeof init?.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined
    const call: Call = { method: init?.method ?? 'GET', path: url.pathname, url, init, body }
    calls.push(call)
    return handler(call)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

let navigate: NavigateFunction

/** Shows where the router is now (and the navigation state), so tests can check navigation. */
function LocationProbe() {
  const location = useLocation()
  const here = useNavigate()
  useEffect(() => {
    navigate = here
  }, [here])
  return (
    <div data-testid="location" data-state={JSON.stringify(location.state ?? null)}>
      {location.pathname + location.search}
    </div>
  )
}

/** Presses the browser's Back button. */
export function goBack(): Promise<void> {
  return act(async () => {
    await navigate(-1)
  })
}

/** Renders the real console at a URL. */
export function renderApp(url: string) {
  const user = userEvent.setup()
  const view = render(
    <MemoryRouter initialEntries={[url]}>
      <App />
      <Routes>
        <Route path="*" element={<LocationProbe />} />
      </Routes>
    </MemoryRouter>,
  )
  return { user, ...view }
}

/** Answers the open "Are you sure?" with one of its buttons, after checking what it says. */
export async function answerDialog(user: UserEvent, button: string, text?: string): Promise<void> {
  const dialog = await screen.findByRole('dialog')
  if (text !== undefined) {
    expect(dialog).toHaveTextContent(text)
  }
  await user.click(within(dialog).getByRole('button', { name: button }))
}
