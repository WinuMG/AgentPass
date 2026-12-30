import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { AuditRow } from '../api/audit.ts'
import type { SecuritySummary } from '../api/security.ts'
import { fakeServer, jsonResponse, me, renderApp, type Call } from '../test/helpers.tsx'

const DAY_MS = 24 * 60 * 60 * 1000
const MEDIBOT = '11111111-1111-1111-1111-111111111111'

const SUMMARY: SecuritySummary = {
  from: '2026-12-30T10:00:00Z',
  to: '2026-12-31T10:00:00Z',
  refusedCalls: 1204,
  limitsReached: 2,
  suspensions: 0,
  agents: [
    { agentId: MEDIBOT, agentName: 'MediBot', count: 1200 },
    { agentId: '99999999-9999-9999-9999-999999999999', agentName: null, count: 4 },
  ],
}

function event(id: number, type: string, details: Record<string, unknown>): AuditRow {
  return {
    id,
    type,
    details,
    time: '2026-12-31T09:30:00Z',
    userId: null,
    userEmail: null,
    agentId: MEDIBOT,
    agentName: 'MediBot',
    clientId: 'agent-medibot-x7k2',
    scopes: [],
    ip: null,
    result: 'denied',
    correlationId: null,
  }
}

const EVENTS = [
  event(12, 'agent.suspended', { reason: 'It books at night' }),
  event(11, 'agent.limit_reached', { tool: 'search_doctors', per_minute: 10 }),
  event(10, 'mcp.access_denied', { tool: 'book_appointment', reason: 'policy_time_window' }),
  event(9, 'mcp.access_denied', { tool: 'new_tool', reason: 'new_reason' }),
]

const server = (items = EVENTS, total = items.length, summary = SUMMARY) =>
  fakeServer((call) =>
    call.path === '/admin/api/security/summary'
      ? jsonResponse(200, summary)
      : jsonResponse(200, { items, page: 0, size: 20, total }),
  )

const last = (calls: Call[], path: string) =>
  calls.filter((call) => call.path === `/admin/api/security/${path}`).at(-1)!.url.searchParams

describe('Security page', () => {
  it('shows each number, and opens the audit log with the same event and time', async () => {
    const calls = server()
    renderApp('/security')

    const refused = await screen.findByRole('link', { name: /^Refused tool calls\s*1,204/ })
    expect(screen.getByRole('link', { name: /^Limits reached\s*2/ })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /^Suspensions\s*0/ })).toBeInTheDocument()
    const link = new URL(refused.getAttribute('href')!, 'http://console.test')
    expect(link.pathname).toBe('/audit')
    expect(link.searchParams.get('type')).toBe('mcp.access_denied')
    const from = last(calls, 'summary').get('from')!
    expect(new Date(link.searchParams.get('from')!).toISOString()).toBe(from)
    // The numbers and the list are about the same time: never more than a day.
    // The rows are for the time that was counted, also when the page stays open for hours.
    expect(last(calls, 'events').get('from')).toBe(SUMMARY.from)
    expect(last(calls, 'events').get('to')).toBe(SUMMARY.to)
    expect(Date.now() - Date.parse(from)).toBeLessThanOrEqual(DAY_MS)
    expect(Date.now() - Date.parse(from)).toBeGreaterThan(DAY_MS - 61_000)
  })

  it('names the agents that were refused most, also a deleted one', async () => {
    server()
    renderApp('/security')

    const table = await screen.findByRole('table', { name: 'Agents with the most refused calls' })
    expect(within(table).getByRole('link', { name: 'MediBot' })).toHaveAttribute('href', `/agents/${MEDIBOT}`)
    expect(within(table).getByText('1,200')).toBeInTheDocument()
    expect(within(table).getByText('Deleted agent')).toBeInTheDocument()
    expect(
      within(table).getByRole('link', { name: 'Show refused calls of MediBot in the audit log' }).getAttribute('href'),
    ).toContain(`agentId=${MEDIBOT}`)
  })

  it('says in words what happened and why, and opens each event', async () => {
    server()
    renderApp('/security')

    const table = await screen.findByRole('table', { name: 'Security events' })
    await within(table).findByText('It books at night')
    const [, suspended, limited, denied, unknown] = within(table).getAllByRole('row')
    expect(suspended).toHaveTextContent('Agent suspended')
    expect(limited).toHaveTextContent('More than 10 calls in a minute')
    expect(limited).toHaveTextContent('Search doctors')
    expect(denied).toHaveTextContent('A policy does not allow it at this time')
    expect(denied).toHaveTextContent('Book appointments')
    expect(unknown).toHaveTextContent('new_reason')
    expect(within(denied!).getByRole('link', { name: /in the audit log/ })).toHaveAttribute('href', '/audit?id=10')
  })

  it('keeps the period, the kind of event and the page in the address', async () => {
    const calls = server(EVENTS, 45)
    const { user } = renderApp('/security')

    await user.click(await screen.findByRole('button', { name: 'Older' }))
    await waitFor(() => expect(last(calls, 'events').get('page')).toBe('1'))
    await user.selectOptions(screen.getByLabelText('Event'), 'agent.limit_reached')
    await waitFor(() => expect(last(calls, 'events').get('type')).toBe('agent.limit_reached'))
    expect(last(calls, 'events').get('page')).toBe('0')

    await user.selectOptions(screen.getByLabelText('Period'), '30')
    await waitFor(() => expect(Date.now() - Date.parse(last(calls, 'summary').get('from')!)).toBeGreaterThan(29 * DAY_MS))
    expect(last(calls, 'events').get('type')).toBe('agent.limit_reached')
    expect(screen.getByTestId('location')).toHaveTextContent('/security?type=agent.limit_reached&days=30')
  })

  it('says so when nothing was stopped, and when it cannot load', async () => {
    let broken = true
    fakeServer((call) => {
      if (call.path.endsWith('/events')) {
        return jsonResponse(200, { items: [], page: 0, size: 20, total: 0 })
      }
      return broken
        ? jsonResponse(503, { status: 503, detail: 'Not available now' })
        : jsonResponse(200, { ...SUMMARY, refusedCalls: 0, limitsReached: 0, agents: [] })
    })
    const { user } = renderApp('/security')

    expect(await screen.findByText('Nothing was stopped.')).toBeInTheDocument()
    expect(await screen.findByRole('alert')).toHaveTextContent('Something went wrong on the server')
    broken = false
    await user.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByRole('link', { name: /^Refused tool calls\s*0/ })).toBeInTheDocument()
  })

  it('is not for a developer', async () => {
    fakeServer(() => jsonResponse(200, []), me('DEVELOPER'))
    renderApp('/security')

    expect(await screen.findByRole('heading', { name: 'Your role does not include this page' })).toBeInTheDocument()
  })
})
