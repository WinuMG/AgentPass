import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

const ACCOUNT = { email: 'kasun@example.com', authTime: '2026-11-09T10:00:00Z', loginMethod: 'password' }

describe('AccountPage', () => {
  it('shows who is logged in', async () => {
    mockFetch(jsonResponse(200, ACCOUNT))

    renderApp('/account')

    expect(await screen.findByText('kasun@example.com')).toBeInTheDocument()
    expect(screen.getByText(/Logged in as/)).toBeInTheDocument()
  })

  it('links to the connected agents page', async () => {
    mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, []))

    renderApp('/account')

    expect(await screen.findByRole('link', { name: 'See and revoke them' })).toHaveAttribute('href', '/account/agents')
  })

  it('shows an overview of agents, approvals waiting and sign-in, each linking to its page', async () => {
    mockFetch(
      jsonResponse(200, { ...ACCOUNT, totpEnabled: true, connectedAgents: 2, approvalsWaiting: 1 }),
      jsonResponse(200, [{ id: 'p1', name: 'Laptop', createdAt: '2026-11-09T10:00:00Z', lastUsedAt: null }]),
    )

    renderApp('/account')

    const overview = await screen.findByRole('region', { name: 'Overview' })
    expect(within(overview).getByRole('link', { name: /2\s*Connected agents/ })).toHaveAttribute(
      'href',
      '/account/agents',
    )
    expect(within(overview).getByRole('link', { name: /1\s*Approval waiting/ })).toHaveAttribute('href', '/approve')
    expect(await within(overview).findByRole('link', { name: /1\s*Passkey · 2-step on/ })).toHaveAttribute(
      'href',
      '#passkeys',
    )
    expect(screen.queryByRole('link', { name: 'Open the admin console' })).not.toBeInTheDocument()
  })

  it('says when there are no agents yet', async () => {
    mockFetch(jsonResponse(200, { ...ACCOUNT, connectedAgents: 0, approvalsWaiting: 0 }), jsonResponse(200, []))

    renderApp('/account')

    expect(await screen.findByRole('link', { name: /0\s*No agents yet/ })).toBeInTheDocument()
  })

  it.each([
    ['an admin', true],
    ['a developer or an auditor', false],
  ])('gives %s a button to the admin console', async (_who, admin) => {
    mockFetch(
      jsonResponse(200, { ...ACCOUNT, admin, consoleUrl: 'http://localhost:5174' }),
      jsonResponse(200, []),
    )

    renderApp('/account')

    expect(await screen.findByRole('link', { name: 'Open the admin console' })).toHaveAttribute(
      'href',
      'http://localhost:5174',
    )
  })

  it('sends people who are not logged in to the login page', async () => {
    mockFetch(jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' }))

    renderApp('/account')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login'))
  })

  it('logs out and says so on the login page', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, []), jsonResponse(204))
    const { user } = renderApp('/account')
    await screen.findByText('kasun@example.com')

    await user.click(screen.getByRole('button', { name: 'Log out' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login?logout'))
    expect(screen.getByRole('status')).toHaveTextContent('You have been logged out')
    expect(fetchMock.mock.calls[2]![0]).toBe('/api/auth/logout')
  })
})
