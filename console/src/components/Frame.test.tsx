import { screen, waitFor, within } from '@testing-library/react'
import { beforeEach, expect, it, vi } from 'vitest'
import { leaveFor } from '../navigation.ts'
import { fakeServer, giveCsrfCookie, jsonResponse, me, mockFetch, renderApp } from '../test/helpers.tsx'

vi.mock('../navigation.ts', () => ({ leaveFor: vi.fn<(url: string) => void>() }))

beforeEach(() => vi.mocked(leaveFor).mockClear())

it('shows who is logged in, the way to the own account, and every page of the console', async () => {
  fakeServer(() => jsonResponse(200, []))
  renderApp('/apps')

  expect(await screen.findByText('admin@example.com')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: 'Your account' }).getAttribute('href')).toMatch(/\/account$/)
  const menu = screen.getByRole('navigation', { name: 'Console' })
  expect(within(menu).getAllByRole('link').map((link) => link.textContent)).toEqual([
    'Overview',
    'Users',
    'Apps',
    'Agents',
    'Policies',
    'Playground',
    'Permissions given',
    'Security',
    'Audit log',
  ])
  expect(within(menu).getByRole('link', { name: 'Apps' })).toHaveAttribute('aria-current', 'page')
})

it.each([
  ['DEVELOPER' as const, ['Overview', 'Agents']],
  ['AUDITOR' as const, ['Overview', 'Users', 'Apps', 'Agents', 'Policies', 'Playground', 'Permissions given', 'Security', 'Audit log']],
])('shows a %s only the pages of that role', async (role, pages) => {
  fakeServer(() => jsonResponse(200, []), me(role))
  renderApp('/agents')

  const menu = await screen.findByRole('navigation', { name: 'Console' })
  expect(within(menu).getAllByRole('link').map((link) => link.textContent)).toEqual(pages)
})

it.each(['/users', '/apps', '/apps/new', '/policies', '/policies/new', '/playground', '/consents', '/security', '/audit'])(
  'says so when a developer opens %s, and asks the server for nothing',
  async (address) => {
    const calls = fakeServer(() => jsonResponse(200, []), me('DEVELOPER'))
    renderApp(address)

    expect(
      await screen.findByRole('heading', { name: 'Your role does not include this page' }),
    ).toBeInTheDocument()
    expect(calls).toHaveLength(0)
  },
)

it('logs out and goes to the login page', async () => {
  giveCsrfCookie()
  const calls = fakeServer((call) => (call.method === 'POST' ? jsonResponse(204) : jsonResponse(200, [])))
  const { user } = renderApp('/apps')

  await user.click(await screen.findByRole('button', { name: 'Log out' }))

  await waitFor(() => expect(leaveFor).toHaveBeenCalledOnce())
  expect(vi.mocked(leaveFor).mock.calls[0]![0]).toMatch(/\/login\?logout=/)
  const sent = calls.find((call) => call.method === 'POST')!
  expect(sent.path).toBe('/api/auth/logout')
  expect(new Headers(sent.init?.headers).get('X-XSRF-TOKEN')).toBe('csrf-token-1')
})

it('stays and says so when logging out did not work', async () => {
  giveCsrfCookie()
  fakeServer((call) =>
    call.method === 'POST' ? jsonResponse(500, { status: 500, detail: 'Not now' }) : jsonResponse(200, []),
  )
  const { user } = renderApp('/apps')

  await user.click(await screen.findByRole('button', { name: 'Log out' }))

  expect(await screen.findByRole('alert')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: 'Log out' })).toBeEnabled()
  expect(leaveFor).not.toHaveBeenCalled()
})

it('opens and closes the menu of a phone, also with Escape', async () => {
  fakeServer(() => jsonResponse(200, []))
  const { user } = renderApp('/apps')

  await user.click(await screen.findByRole('button', { name: 'Open the menu' }))
  expect(screen.getByRole('button', { name: 'Close the menu' })).toHaveAttribute('aria-expanded', 'true')
  await user.keyboard('{Escape}')

  expect(screen.getByRole('button', { name: 'Open the menu' })).toHaveFocus()
})

it('shows no menu to someone without a role', async () => {
  mockFetch(jsonResponse(403, { status: 403, code: 'forbidden', detail: 'No role' }))
  renderApp('/')

  expect(await screen.findByRole('heading')).toBeInTheDocument()
  expect(screen.queryByRole('navigation')).not.toBeInTheDocument()
})
