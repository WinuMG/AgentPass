import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AuditRow } from '../api/audit.ts'
import { agent } from '../test/agents.ts'
import { account, fakeServer, jsonResponse, renderApp, type Call } from '../test/helpers.tsx'

const KASUN = account({ id: '00000000-0000-0000-0000-000000000002', email: 'kasun@example.com', roles: [] })
const MEDIBOT = agent()
const OPTIONS = {
  types: ['login.success', 'login.failure', 'token.exchanged', 'token.exchange_denied'],
  results: ['success', 'failure', 'denied', 'blocked'],
}

function row(overrides: Partial<AuditRow> = {}): AuditRow {
  return {
    id: 1,
    time: '2026-12-07T10:31:05Z',
    type: 'token.exchanged',
    userId: KASUN.id,
    userEmail: KASUN.email,
    agentId: MEDIBOT.id,
    agentName: MEDIBOT.name,
    clientId: MEDIBOT.clientId,
    scopes: ['doctors:read'],
    ip: '203.0.113.7',
    result: 'success',
    details: { resource: 'https://mcp.medibot.local', consent_id: '33333333-3333-3333-3333-333333333333' },
    correlationId: '44444444-4444-4444-4444-444444444444',
    ...overrides,
  }
}

const EXCHANGED = row()
const DENIED = row({
  id: 2,
  type: 'token.exchange_denied',
  scopes: ['payments:write'],
  result: 'denied',
  details: { error: 'invalid_scope', reason: 'risky_scope' },
})
const FAILED = row({
  id: 3,
  type: 'login.failure',
  agentId: null,
  agentName: null,
  clientId: null,
  scopes: [],
  result: 'failure',
  details: { method: 'password', reason: 'bad_password' },
})
const GONE = row({ id: 4, type: 'login.success', userEmail: null, agentId: null, agentName: null, clientId: null })

const page = (items: AuditRow[], total = items.length) => ({ items, page: 0, size: 50, total })

/** A fake server for the page: options, agents, users, and the audit search from {@code search}. */
function server(search: (call: Call) => Response | Promise<Response> = () => jsonResponse(200, page([]))) {
  return fakeServer((call) => {
    switch (call.path) {
      case '/admin/api/audit/options':
        return jsonResponse(200, OPTIONS)
      case '/admin/api/agents':
        return jsonResponse(200, [MEDIBOT])
      case '/admin/api/users':
        return jsonResponse(200, { items: [KASUN], page: 0, size: 20, total: 1 })
      default:
        return search(call)
    }
  })
}

const searches = (calls: Call[]) => calls.filter((call) => call.path === '/admin/api/audit')

/** The last request has been answered (the next auto-refresh is only planned after that). */
const settled = () => waitFor(() => expect(screen.getByRole('button', { name: 'Refresh now' })).toBeEnabled())

function rowOf(id: number): HTMLElement {
  return screen.getByTestId(`audit-row-${id}`)
}

afterEach(() => {
  vi.useRealTimers()
})

describe('Audit page', () => {
  it('shows each event with its user and agent; denied and blocked are red, failures amber, both in words', async () => {
    server(() => jsonResponse(200, page([EXCHANGED, DENIED, FAILED, GONE, row({ id: 5, result: 'blocked' })])))
    renderApp('/audit')

    await screen.findByTestId('audit-row-2')
    const denied = rowOf(2)
    expect(denied).toHaveClass('result-denied')
    expect(within(denied).getByText('Denied')).toBeInTheDocument()
    expect(within(denied).getByText('Agent refused a token')).toBeInTheDocument()
    expect(within(denied).getByText('token.exchange_denied')).toBeInTheDocument()
    expect(within(denied).getByText('payments:write')).toBeInTheDocument()
    expect(within(denied).getByText('MediBot')).toBeInTheDocument()
    expect(within(denied).getByText('kasun@example.com')).toBeInTheDocument()
    expect(within(denied).getByText('203.0.113.7')).toBeInTheDocument()
    expect(rowOf(5)).toHaveClass('result-blocked')
    expect(within(rowOf(5)).getByText('Blocked')).toBeInTheDocument()
    expect(rowOf(3)).toHaveClass('result-failure')
    expect(within(rowOf(3)).getByText('Failed')).toBeInTheDocument()
    expect(rowOf(1)).toHaveClass('result-success')
    expect(within(rowOf(1)).getByText('OK')).toBeInTheDocument()
    expect(within(rowOf(4)).getByText('Deleted account')).toBeInTheDocument()
    expect(screen.getByText('5 events')).toBeInTheDocument()
    expect(screen.getByText(/^Updated /)).toBeInTheDocument()
  })

  it('turns every filter into the URL and the request, and Clear filters removes them all', async () => {
    const calls = server()
    const { user } = renderApp('/audit')
    await screen.findByText('Nothing has happened yet.')
    await screen.findByRole('option', { name: 'Agent refused a token' })
    await screen.findByRole('option', { name: 'MediBot (agent-medibot-x7k2)' })

    await user.selectOptions(screen.getByLabelText('Event'), 'token.exchange_denied')
    await user.selectOptions(screen.getByLabelText('Agent'), MEDIBOT.id)
    await user.selectOptions(screen.getByLabelText('Result'), 'denied')
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-12-07T10:00' } })
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-12-07T11:30' } })

    await waitFor(() => expect(searches(calls).at(-1)!.url.searchParams.get('to')).not.toBeNull())
    const sent = searches(calls).at(-1)!.url.searchParams
    expect(sent.get('type')).toBe('token.exchange_denied')
    expect(sent.get('agentId')).toBe(MEDIBOT.id)
    expect(sent.get('result')).toBe('denied')
    expect(sent.get('from')).toBe(new Date('2026-12-07T10:00').toISOString())
    expect(sent.get('to')).toBe(new Date(new Date('2026-12-07T11:30').getTime() + 59_999).toISOString())
    const location = screen.getByTestId('location').textContent!
    for (const part of ['type=token.exchange_denied', `agentId=${MEDIBOT.id}`, 'result=denied', 'from=2026-12-07T10']) {
      expect(location).toContain(part)
    }
    expect(await screen.findByText('No event matches these filters.')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Clear filters' }))

    expect(screen.getByTestId('location')).toHaveTextContent(/^\/audit$/)
    await waitFor(() => expect(searches(calls).at(-1)!.url.searchParams.get('type')).toBeNull())
    expect([...searches(calls).at(-1)!.url.searchParams.keys()]).toEqual(['page', 'size'])
    expect(screen.getByRole('button', { name: 'Clear filters' })).toBeDisabled()
  })

  it('opens a filtered link as it was shared', async () => {
    const calls = server(() => jsonResponse(200, page([DENIED])))
    renderApp(`/audit?type=token.exchange_denied&userId=${KASUN.id}&user=kasun%40example.com&result=denied&page=1`)

    await screen.findByTestId('audit-row-2')
    const sent = searches(calls)[0]!.url.searchParams
    expect(sent.get('type')).toBe('token.exchange_denied')
    expect(sent.get('userId')).toBe(KASUN.id)
    expect(sent.get('result')).toBe('denied')
    expect(sent.get('page')).toBe('1')
    expect(screen.getByText('kasun@example.com', { selector: 'strong' })).toBeInTheDocument()
    expect(screen.getByLabelText('Result')).toHaveValue('denied')
  })

  it('picks the user by email and sets userId; Change goes back to the search', async () => {
    const calls = server()
    const { user } = renderApp('/audit')
    await screen.findByText('Nothing has happened yet.')

    await user.type(screen.getByLabelText('User (search by email)'), 'kas')
    await user.click(await screen.findByRole('button', { name: 'kasun@example.com' }))

    await waitFor(() => expect(searches(calls).at(-1)!.url.searchParams.get('userId')).toBe(KASUN.id))
    expect(screen.getByTestId('location')).toHaveTextContent(`userId=${KASUN.id}`)
    const change = screen.getByRole('button', { name: 'Change' })
    expect(change).toHaveFocus()

    await user.click(change)

    expect(screen.getByLabelText('User (search by email)')).toHaveFocus()
    await waitFor(() => expect(searches(calls).at(-1)!.url.searchParams.get('userId')).toBeNull())
  })

  it('refuses a time window that ends before it starts, without asking the server', async () => {
    const calls = server()
    renderApp('/audit?from=2026-12-07T11:00&to=2026-12-07T10:00')

    expect(await screen.findByRole('alert')).toHaveTextContent('“To” is before “From”.')
    expect(screen.getByLabelText('To')).toHaveAttribute('aria-invalid', 'true')
    await screen.findByRole('option', { name: 'MediBot (agent-medibot-x7k2)' })
    expect(searches(calls)).toHaveLength(0)
  })

  it('opens the details beside the table, moves focus in, and Escape or Close brings it back', async () => {
    server(() => jsonResponse(200, page([EXCHANGED, DENIED])))
    const { user } = renderApp('/audit')
    await screen.findByTestId('audit-row-2')
    const details = within(rowOf(2)).getByRole('button', { name: /^Details of Agent refused a token/ })

    await user.click(details)

    const panel = screen.getByRole('complementary', { name: 'Agent refused a token' })
    expect(within(panel).getByRole('heading', { name: 'Agent refused a token' })).toHaveFocus()
    expect(details).toHaveAttribute('aria-expanded', 'true')
    expect(within(panel).getByText('reason')).toBeInTheDocument()
    expect(within(panel).getByText('risky_scope')).toBeInTheDocument()
    expect(within(panel).getByText('invalid_scope')).toBeInTheDocument()
    expect(within(panel).getByText(MEDIBOT.clientId)).toBeInTheDocument()
    expect(within(panel).getByText(KASUN.id)).toBeInTheDocument()
    expect(within(panel).getByText(DENIED.correlationId!)).toBeInTheDocument()
    expect(rowOf(2)).toHaveClass('selected')

    await user.keyboard('{Escape}')

    expect(screen.queryByRole('complementary')).not.toBeInTheDocument()
    expect(details).toHaveFocus()
    expect(details).toHaveAttribute('aria-expanded', 'false')

    await user.click(details)
    await user.click(screen.getByRole('button', { name: 'Close' }))
    expect(screen.queryByRole('complementary')).not.toBeInTheDocument()
    expect(details).toHaveFocus()
  })

  it('narrows to the event’s agent from the panel', async () => {
    const calls = server(() => jsonResponse(200, page([DENIED])))
    const { user } = renderApp('/audit')
    await user.click(await within(await screen.findByTestId('audit-row-2')).findByRole('button', { name: /^Details/ }))

    await user.click(screen.getByRole('button', { name: 'Only this agent' }))

    await waitFor(() => expect(searches(calls).at(-1)!.url.searchParams.get('agentId')).toBe(MEDIBOT.id))
    expect(screen.getByRole('complementary')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Only this agent' })).not.toBeInTheDocument()
  })

  it('auto-refresh asks every 5 seconds, keeps the open panel, waits while the tab is hidden, and stops when off', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let visibility: DocumentVisibilityState = 'visible'
    const visibilitySpy = vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility)
    let answers = 0
    const calls = server(() => {
      answers += 1
      return jsonResponse(200, page(answers > 2 ? [row({ id: 9, type: 'token.exchange_denied', result: 'denied' }), DENIED]
        : [DENIED]))
    })
    renderApp('/audit')
    await screen.findByTestId('audit-row-2')
    fireEvent.click(within(rowOf(2)).getByRole('button', { name: /^Details/ }))
    const toggle = screen.getByRole('switch', { name: 'Auto-refresh every 5 seconds' })
    expect(toggle).not.toBeChecked()
    await act(() => vi.advanceTimersByTimeAsync(12_000))
    expect(searches(calls)).toHaveLength(1)

    fireEvent.click(toggle)
    await waitFor(() => expect(searches(calls)).toHaveLength(2))
    await settled()
    await act(() => vi.advanceTimersByTimeAsync(5_000))
    await waitFor(() => expect(searches(calls)).toHaveLength(3))
    await settled()
    expect(await screen.findByTestId('audit-row-9')).toHaveClass('result-denied')
    expect(screen.getByRole('complementary')).toBeInTheDocument()

    visibility = 'hidden'
    await act(() => vi.advanceTimersByTimeAsync(15_000))
    expect(searches(calls)).toHaveLength(3)
    visibility = 'visible'
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'))
    })
    await waitFor(() => expect(searches(calls)).toHaveLength(4))
    await settled()

    fireEvent.click(toggle)
    await act(() => vi.advanceTimersByTimeAsync(15_000))
    expect(searches(calls)).toHaveLength(4)
    visibilitySpy.mockRestore()
  })

  it('names a filter the server refuses, and never shows raw server errors', async () => {
    server((call) =>
      call.url.searchParams.get('type') === 'login.maybe'
        ? jsonResponse(400, { status: 400, code: 'validation_failed', errors: { type: 'Unknown event type' } })
        : jsonResponse(500, { status: 500, detail: 'NullPointerException at AuditQueries' }),
    )
    const first = renderApp('/audit?type=login.maybe')

    expect(await screen.findByText('This filter cannot be used: Unknown event type')).toBeInTheDocument()
    first.unmount()

    renderApp('/audit')
    expect(await screen.findByText('Something went wrong on the server. Please try again.')).toBeInTheDocument()
    expect(screen.queryByText(/NullPointerException/)).not.toBeInTheDocument()
    expect(screen.queryByText('Nothing has happened yet.')).not.toBeInTheDocument()
  })

  it('opens one event from a link, and goes back to all of them', async () => {
    const calls = server((call) =>
      jsonResponse(200, page(call.url.searchParams.has('id') ? [DENIED] : [EXCHANGED, DENIED])),
    )
    const { user } = renderApp('/audit?id=2&type=login.success')

    const panel = await screen.findByRole('complementary')
    expect(panel).toHaveTextContent('risky_scope')
    const asked = searches(calls).at(-1)!.url.searchParams
    expect(asked.get('id')).toBe('2')
    expect(asked.has('type')).toBe(false)

    await user.click(screen.getByRole('button', { name: 'Show all events' }))
    expect(await screen.findByTestId('audit-row-1')).toBeInTheDocument()
    expect(screen.queryByRole('complementary')).not.toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/audit$/)
  })

  it('keeps a linked event closed after a refresh, and searches on from it', async () => {
    const calls = server((call) =>
      jsonResponse(200, page(call.url.searchParams.has('id') ? [DENIED] : [EXCHANGED, DENIED])),
    )
    const { user } = renderApp('/audit?id=2')
    await screen.findByRole('complementary')
    await user.keyboard('{Escape}')
    const before = searches(calls).length
    await user.click(screen.getByRole('button', { name: /^Refresh/ }))
    await waitFor(() => expect(searches(calls).length).toBeGreaterThan(before))
    await waitFor(() => expect(screen.getByTestId('audit-row-2')).toBeInTheDocument())
    expect(screen.queryByRole('complementary')).not.toBeInTheDocument()

    await user.click(within(screen.getByTestId('audit-row-2')).getByRole('button', { name: /^Details/ }))
    await user.click(screen.getByRole('button', { name: 'Only this agent' }))
    expect(await screen.findByTestId('audit-row-1')).toBeInTheDocument()
    const asked = searches(calls).at(-1)!.url.searchParams
    expect(asked.has('id')).toBe(false)
    expect(asked.get('agentId')).toBe(DENIED.agentId)
  })
})
