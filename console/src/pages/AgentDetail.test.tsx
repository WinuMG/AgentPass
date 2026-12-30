import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { agentDetail, limit } from '../test/agents.ts'
import { answerDialog, fakeServer, giveCsrfCookie, jsonResponse, me, renderApp } from '../test/helpers.tsx'
import { policy } from '../test/policies.ts'

const ADDRESS = '/agents/11111111-1111-1111-1111-111111111111'

describe('The page of one agent', () => {
  it('shows everything about it, and its policies in plain words', async () => {
    const calls = fakeServer(() =>
      jsonResponse(200, {
        ...agentDetail({ allowedResources: [] }),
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
      return jsonResponse(200, agentDetail({ status: suspended ? 'suspended' : 'active' }))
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
      call.method === 'DELETE' ? jsonResponse(204) : jsonResponse(200, agentDetail()),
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
    fakeServer(() => jsonResponse(200, agentDetail({ policies: [policy()] })), me('DEVELOPER'))
    renderApp(ADDRESS)

    expect(await screen.findByText('Bookings need a yes')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /MediBot/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Change limit' })).not.toBeInTheDocument()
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

  it('shows how much of this minute is used, and when it starts again', async () => {
    const resetsAt = '2026-12-30T10:42:30Z'
    let now = limit({ perMinute: 10, used: 4, resetsAt })
    fakeServer(() => jsonResponse(200, agentDetail({ limit: now })))
    const { user } = renderApp(ADDRESS)

    expect(await screen.findByText('10 calls a minute')).toBeInTheDocument()
    expect(screen.getByText('4 of 10')).toBeInTheDocument()
    expect(screen.getByText(new Date(resetsAt).toLocaleTimeString())).toBeInTheDocument()
    expect(screen.queryByText('Limit reached')).not.toBeInTheDocument()

    now = limit({ perMinute: 10, used: 25, resetsAt })
    await user.click(screen.getByRole('button', { name: 'Refresh' }))
    expect(await screen.findByText('Limit reached')).toBeInTheDocument()
    expect(screen.getByText(/10 of 10/)).toBeInTheDocument()
  })

  it('changes the limit with the version it was based on', async () => {
    giveCsrfCookie()
    let now = limit({ version: 2 })
    const calls = fakeServer((call) => {
      if (call.method === 'PUT') {
        now = limit({ enabled: false, perMinute: 15, version: 3, used: 1 })
        return jsonResponse(200, now)
      }
      return jsonResponse(200, agentDetail({ limit: now }))
    })
    const { user } = renderApp(ADDRESS)

    await user.click(await screen.findByRole('button', { name: 'Change limit' }))
    const field = screen.getByRole('spinbutton', { name: 'Calls a minute' })
    expect(field).toHaveFocus()
    await user.clear(field)
    await user.click(screen.getByRole('button', { name: 'Save limit' }))
    expect(screen.getByRole('alert')).toHaveTextContent('Give a whole number from 1 to 10000.')
    expect(calls.some((call) => call.method === 'PUT')).toBe(false)

    await user.type(field, '15')
    await user.click(screen.getByRole('switch', { name: 'Limit switched on' }))
    await user.click(screen.getByRole('button', { name: 'Save limit' }))

    expect(await screen.findByText('No limit')).toBeInTheDocument()
    expect(screen.getByText('1 call')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'PUT')).toMatchObject({
      path: `/admin/api${ADDRESS}/limit`,
      body: { enabled: false, perMinute: 15, version: 2 },
    })
  })

  it('offers the newest limit when somebody else saved first', async () => {
    giveCsrfCookie()
    let now = limit()
    fakeServer((call) => {
      if (call.method === 'PUT') {
        now = limit({ perMinute: 30, version: 1 })
        return jsonResponse(409, { status: 409, code: 'limit_changed', detail: 'Somebody else changed this limit' })
      }
      return jsonResponse(200, agentDetail({ limit: now }))
    })
    const { user } = renderApp(ADDRESS)

    await user.click(await screen.findByRole('button', { name: 'Change limit' }))
    await user.click(screen.getByRole('button', { name: 'Save limit' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Somebody else changed this limit')
    await user.click(screen.getByRole('button', { name: 'Load the newest limit' }))

    expect(await screen.findByText('30 calls a minute')).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })
})
