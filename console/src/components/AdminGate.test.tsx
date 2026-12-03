import { fireEvent, screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { account, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

const EMPTY_PAGE = { items: [], page: 0, size: 20, total: 0 }

describe('AdminGate', () => {
  it('asks to log in when there is no session', async () => {
    mockFetch(jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Log in first' }))
    renderApp('/users')

    expect(await screen.findByRole('heading', { name: 'Please log in to AgentPass' })).toBeInTheDocument()
    const link = screen.getByRole('link', { name: 'Open AgentPass login' })
    // Same tab: after the login AgentPass sends an admin straight back to the console.
    expect(link).toHaveAttribute('href', 'http://localhost:8080/login?to=console')
    expect(link).not.toHaveAttribute('target')
  })

  it('says when the account is not an admin', async () => {
    mockFetch(jsonResponse(403, { status: 403, code: 'forbidden', detail: 'Admins only' }))
    renderApp('/users')

    expect(await screen.findByRole('heading', { name: 'Your account is not an admin' })).toBeInTheDocument()
  })

  it('asks for a passkey or 2-step login after a password-only login', async () => {
    mockFetch(jsonResponse(403, { status: 403, code: 'strong_login_required', detail: 'Stronger login' }))
    renderApp('/users')

    expect(
      await screen.findByText('Log in with a passkey or 2-step verification to use the console.'),
    ).toBeInTheDocument()
  })

  it('checks again when the tab gets focus after logging in elsewhere', async () => {
    const fetchMock = mockFetch(
      jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Log in first' }),
      jsonResponse(200, account()),
      jsonResponse(200, EMPTY_PAGE),
    )
    renderApp('/users')
    await screen.findByRole('heading', { name: 'Please log in to AgentPass' })

    fireEvent.focus(window)

    expect(await screen.findByRole('heading', { name: 'Users' })).toBeInTheDocument()
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(3))
    expect(fetchMock.mock.calls[1]![0]).toBe('/admin/api/me')
  })

  it('shows a plain message when the server cannot be reached', async () => {
    const fetchMock = mockFetch()
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'))
    renderApp('/users')

    expect(await screen.findByText('Cannot reach AgentPass. Is the server running?')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Open AgentPass login' })).not.toBeInTheDocument()
  })
})
