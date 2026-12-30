import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { agent } from '../test/agents.ts'
import { answerDialog, fakeServer, giveCsrfCookie, jsonResponse, me, renderApp } from '../test/helpers.tsx'
import { policy } from '../test/policies.ts'

const ADDRESS = '/agents/11111111-1111-1111-1111-111111111111'

describe('The page of one agent', () => {
  it('shows everything about it, and its policies in plain words', async () => {
    const calls = fakeServer(() =>
      jsonResponse(200, {
        ...agent({ allowedResources: [] }),
        policies: [
          policy(),
          policy({ id: '3', name: 'Daytime', type: 'TIME_WINDOW', enabled: false, appliesToAll: true,
            config: { actions: ['pay'], start: '22:00', end: '06:00', timeZone: 'Asia/Colombo' } }),
          policy({ id: '4', name: 'Broken', type: 'SCOPE_RESTRICTION', readable: false }),
        ],
      }),
    )
    renderApp(ADDRESS)

    expect(await screen.findByRole('heading', { level: 1, name: 'MediBot' })).toBeInTheDocument()
    expect(calls[0]!.path).toBe(`/admin/api${ADDRESS}`)
    expect(screen.getByText('agent-medibot-x7k2')).toBeInTheDocument()
    expect(screen.getByText('http://localhost:3000/callback')).toBeInTheDocument()
    expect(screen.getByText('none (register again to add one)')).toBeInTheDocument()

    const [first, second, third] = within(document.querySelector<HTMLElement>('.rules')!).getAllByRole('listitem')
    expect(first).toHaveTextContent('Book appointments: a person approves each one')
    expect(within(first!).getByText('On')).toBeInTheDocument()
    expect(second).toHaveTextContent('Allowed hours, for every agent')
    expect(second).toHaveTextContent('Pay: only from 22:00 to 06:00 the next day (Asia/Colombo)')
    expect(within(second!).getByText('Off')).toBeInTheDocument()
    expect(third).toHaveTextContent('refuses everything')
    expect(within(third!).getByText('Cannot be read')).toBeInTheDocument()

    expect(screen.getByRole('link', { name: 'Bookings need a yes' })).toHaveAttribute(
      'href',
      '/policies/22222222-2222-2222-2222-222222222222',
    )
    expect(screen.getByRole('link', { name: /audit log/ })).toHaveAttribute(
      'href',
      '/audit?agentId=11111111-1111-1111-1111-111111111111',
    )
  })

  it('suspends it from here and shows the new state', async () => {
    giveCsrfCookie()
    let suspended = false
    const calls = fakeServer((call) => {
      if (call.method === 'POST') {
        suspended = true
        return jsonResponse(204)
      }
      return jsonResponse(200, { ...agent({ status: suspended ? 'suspended' : 'active' }), policies: [] })
    })
    const { user } = renderApp(ADDRESS)

    await user.click(await screen.findByRole('button', { name: 'Suspend MediBot' }))
    await user.type(screen.getByLabelText('Reason'), 'It books at night')
    await answerDialog(user, 'Suspend')

    expect(await screen.findByRole('button', { name: 'Activate MediBot' })).toBeInTheDocument()
    expect(screen.getByText('Suspended')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'POST')!.path).toBe(`/admin/api${ADDRESS}/suspend`)
  })

  it('says so after it was deleted, and asks for it no more', async () => {
    giveCsrfCookie()
    const calls = fakeServer((call) =>
      call.method === 'DELETE' ? jsonResponse(204) : jsonResponse(200, { ...agent(), policies: [] }),
    )
    const { user } = renderApp(ADDRESS)

    await user.click(await screen.findByRole('button', { name: 'More for MediBot' }))
    await user.click(screen.getByRole('menuitem', { name: 'Delete MediBot' }))
    await user.type(screen.getByLabelText(/to confirm/), 'agent-medibot-x7k2')
    await answerDialog(user, 'Delete agent')

    expect(await screen.findByText('MediBot was deleted.')).toBeInTheDocument()
    expect(screen.queryByText('Client id')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /MediBot/ })).not.toBeInTheDocument()
    expect(calls.filter((call) => call.method === 'GET')).toHaveLength(1)
  })

  it('shows its owner the policies, but no button and no link that is not theirs', async () => {
    fakeServer(() => jsonResponse(200, { ...agent(), policies: [policy()] }), me('DEVELOPER'))
    renderApp(ADDRESS)

    expect(await screen.findByText('Bookings need a yes')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /MediBot/ })).not.toBeInTheDocument()
    for (const name of ['Bookings need a yes', 'All policies', /audit log/]) {
      expect(screen.queryByRole('link', { name })).not.toBeInTheDocument()
    }
  })

  it('shows the refusal for an agent that is not there', async () => {
    fakeServer(() => jsonResponse(404, { status: 404, code: 'not_found', detail: 'No such agent' }))
    renderApp(ADDRESS)

    expect(await screen.findByRole('alert')).toHaveTextContent('No such agent')
    expect(screen.queryByText('Loading…')).not.toBeInTheDocument()
  })
})
