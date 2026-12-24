import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { ConsentView } from '../api/consents.ts'
import { fakeServer, giveCsrfCookie, goBack, jsonResponse, renderApp } from '../test/helpers.tsx'

function consent(overrides: Partial<ConsentView> = {}): ConsentView {
  return {
    id: '33333333-3333-3333-3333-333333333333',
    userId: '00000000-0000-0000-0000-000000000002',
    userEmail: 'kasun@example.com',
    agentId: '11111111-1111-1111-1111-111111111111',
    agentName: 'MediBot',
    agentClientId: 'agent-medibot-x7k2',
    scopes: ['openid', 'appointments:book'],
    createdAt: '2026-12-02T09:00:00Z',
    expiresAt: '2026-12-03T09:00:00Z',
    revokedAt: null,
    status: 'active',
    ...overrides,
  }
}

const page = (items: ConsentView[]) => ({ items, page: 0, size: 20, total: items.length })

function rowOf(email: string): HTMLElement {
  return screen.getAllByRole('rowheader', { name: email })[0]!.closest('tr')!
}

describe('Consents page', () => {
  it('lists consents in force with user, agent, scopes and status', async () => {
    const calls = fakeServer(() => jsonResponse(200, page([consent()])))
    renderApp('/consents')

    await screen.findByRole('rowheader', { name: 'kasun@example.com' })
    const row = rowOf('kasun@example.com')
    expect(within(row).getByText('MediBot')).toBeInTheDocument()
    expect(within(row).getByText('openid appointments:book')).toBeInTheDocument()
    expect(within(row).getByText('Active')).toBeInTheDocument()
    expect(calls[0]!.url.searchParams.get('status')).toBe('active')
  })

  it('shows every consent with All, without Revoke on ended ones', async () => {
    const calls = fakeServer((call) =>
      jsonResponse(200, page(call.url.searchParams.get('status') === 'all'
        ? [consent(), consent({ id: '4', userEmail: 'nimal@example.com', status: 'revoked' })]
        : [consent()])),
    )
    const { user } = renderApp('/consents')
    await screen.findByRole('rowheader', { name: 'kasun@example.com' })

    await user.click(screen.getByRole('radio', { name: 'All' }))

    const nimal = await screen.findByRole('rowheader', { name: 'nimal@example.com' })
    expect(within(nimal.closest('tr')!).getByText('Revoked')).toBeInTheDocument()
    expect(within(nimal.closest('tr')!).queryByRole('button')).not.toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent('/consents?status=all')
    expect(calls.at(-1)!.url.searchParams.get('status')).toBe('all')
  })

  it('searches by email after a pause, one request for the whole word', async () => {
    const calls = fakeServer(() => jsonResponse(200, page([consent()])))
    const { user } = renderApp('/consents')
    await screen.findByRole('rowheader', { name: 'kasun@example.com' })

    await user.type(screen.getByLabelText('Search by user email'), 'kasun')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/consents?search=kasun'))
    await waitFor(() => expect(calls.at(-1)!.url.searchParams.get('search')).toBe('kasun'))
    expect(calls.filter((call) => call.url.searchParams.get('search')).map((call) =>
      call.url.searchParams.get('search'))).toEqual(['kasun'])
  })

  it('goes to the next page, and Back returns to the one before', async () => {
    const calls = fakeServer(() => jsonResponse(200, { ...page([consent()]), total: 45 }))
    const { user } = renderApp('/consents?status=all')

    await user.click(await screen.findByRole('button', { name: 'Next' }))
    expect(await screen.findByText('Page 2 of 3')).toBeInTheDocument()
    expect(calls.at(-1)!.url.searchParams.get('page')).toBe('1')

    await goBack()

    expect(await screen.findByText('Page 1 of 3')).toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent('/consents?status=all')
  })

  it('revokes after "Are you sure?" and loads the list again', async () => {
    giveCsrfCookie()
    let revoked = false
    const calls = fakeServer((call) => {
      if (call.method === 'POST') {
        revoked = true
        return jsonResponse(204)
      }
      return jsonResponse(200, page(revoked ? [] : [consent()]))
    })
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    const { user } = renderApp('/consents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot for kasun@example.com' }))

    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('It stops at once'))
    expect(await screen.findByRole('status')).toHaveTextContent('MediBot can no longer act for kasun@example.com.')
    expect(await screen.findByText('No agent may act for anyone right now.')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'POST')!.path).toBe(
      '/admin/api/consents/33333333-3333-3333-3333-333333333333/revoke',
    )
  })

  it('does nothing when "Are you sure?" is cancelled', async () => {
    const calls = fakeServer(() => jsonResponse(200, page([consent()])))
    vi.spyOn(window, 'confirm').mockReturnValue(false)
    const { user } = renderApp('/consents')

    await user.click(await screen.findByRole('button', { name: 'Revoke MediBot for kasun@example.com' }))

    expect(calls.every((call) => call.method === 'GET')).toBe(true)
  })
})
