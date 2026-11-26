import { screen, waitFor } from '@testing-library/react'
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
