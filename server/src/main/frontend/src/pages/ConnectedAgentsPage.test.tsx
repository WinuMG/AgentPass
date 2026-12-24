import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

const IN_FIVE_HOURS = new Date(Date.now() + 5 * 60 * 60 * 1000 + 30_000).toISOString()

const MEDIBOT = {
  consentId: '11111111-1111-1111-1111-111111111111',
  agentName: 'MediBot',
  ownerEmail: 'owner@example.com',
  scopes: [
    { name: 'doctors:read', description: 'See the list of doctors' },
    { name: 'appointments:book', description: 'Book appointments for you' },
  ],
  riskyScopes: [{ name: 'payments:write', description: 'Make payments for you' }],
  grantedAt: '2026-12-02T09:00:00Z',
  expiresAt: IN_FIVE_HOURS,
  agentActive: true,
}

function card(name: string): HTMLElement {
  return screen.getByRole('heading', { name }).closest('li')!
}

describe('ConnectedAgentsPage', () => {
  it('shows what each agent may do, what it always asks about, and how long it has left', async () => {
    mockFetch(jsonResponse(200, [MEDIBOT, { ...MEDIBOT, consentId: '2', agentName: 'Helper', agentActive: false }]))
    renderApp('/account/agents')

    expect(await screen.findByRole('heading', { name: 'MediBot' })).toBeInTheDocument()
    const medibot = card('MediBot')
    expect(within(medibot).getByText('Owned by owner@example.com')).toBeInTheDocument()
    expect(within(medibot).getByText('Book appointments for you')).toBeInTheDocument()
    expect(within(medibot).getByText('Will always ask you before:')).toBeInTheDocument()
    expect(within(medibot).getByText('Make payments for you')).toBeInTheDocument()
    expect(within(medibot).getByText(/in 5 hours/)).toBeInTheDocument()
    expect(within(medibot).queryByText(/Paused by an administrator/)).not.toBeInTheDocument()
    expect(within(card('Helper')).getByText(/Paused by an administrator/)).toBeInTheDocument()
  })

  it('says when no agent can act for the user', async () => {
    mockFetch(jsonResponse(200, []))
    renderApp('/account/agents')

    expect(await screen.findByText(/No AI agents can act for you/)).toBeInTheDocument()
  })

  it('revokes after a clear confirmation, and the agent disappears', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(jsonResponse(200, [MEDIBOT]), jsonResponse(204))
    const { user } = renderApp('/account/agents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot…' }))
    const confirm = screen.getByRole('group', { name: 'Revoke MediBot?' })
    expect(confirm).toHaveTextContent('stops at once and must ask you again')
    expect(within(confirm).getByRole('button', { name: 'Keep' })).toHaveFocus()

    await user.click(within(confirm).getByRole('button', { name: 'Revoke MediBot' }))

    expect(await screen.findByRole('status')).toHaveTextContent('MediBot can no longer act for you.')
    expect(screen.queryByRole('heading', { name: 'MediBot' })).not.toBeInTheDocument()
    expect(fetchMock.mock.calls[1]![0]).toBe('/api/account/agents/11111111-1111-1111-1111-111111111111/revoke')
    expect(fetchMock.mock.calls[1]![1]!.method).toBe('POST')
  })

  it('Keep and Escape cancel without asking the server', async () => {
    const fetchMock = mockFetch(jsonResponse(200, [MEDIBOT]))
    const { user } = renderApp('/account/agents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot…' }))
    await user.click(screen.getByRole('button', { name: 'Keep' }))
    expect(screen.queryByRole('group', { name: 'Revoke MediBot?' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Revoke MediBot…' })).toHaveFocus()

    await user.click(screen.getByRole('button', { name: 'Revoke MediBot…' }))
    fireEvent.keyDown(screen.getByRole('button', { name: 'Keep' }), { key: 'Escape' })
    expect(screen.queryByRole('group', { name: 'Revoke MediBot?' })).not.toBeInTheDocument()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(screen.getByRole('heading', { name: 'MediBot' })).toBeInTheDocument()
  })

  it('treats an agent that already ended as gone', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, [MEDIBOT]),
      jsonResponse(404, { status: 404, code: 'not_found', detail: 'No such connected agent' }),
    )
    const { user } = renderApp('/account/agents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot…' }))
    await user.click(screen.getByRole('button', { name: 'Revoke MediBot' }))

    expect(await screen.findByRole('status')).toHaveTextContent('MediBot can no longer act for you.')
    expect(screen.queryByRole('heading', { name: 'MediBot' })).not.toBeInTheDocument()
  })

  it('keeps the agent and shows the error when revoking fails', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(200, [MEDIBOT]), jsonResponse(500, { status: 500, detail: 'boom' }))
    const { user } = renderApp('/account/agents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot…' }))
    await user.click(screen.getByRole('button', { name: 'Revoke MediBot' }))

    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'MediBot' })).toBeInTheDocument()
  })

  it('sends people who are not logged in to the login page, and back here afterwards', async () => {
    mockFetch(jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' }))
    renderApp('/account/agents')

    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent('/login?next=%2Faccount%2Fagents'),
    )
  })
})
