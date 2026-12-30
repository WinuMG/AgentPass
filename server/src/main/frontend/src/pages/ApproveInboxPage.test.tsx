import { act, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Approval } from '../api/approvals.ts'
import { jsonResponse, renderApp } from '../test/helpers.tsx'
import { REFRESH_MS } from './ApproveInboxPage.tsx'

const PAYMENT: Approval = {
  id: 'req-1',
  agentName: 'MediBot',
  bindingMessage: 'Pay LKR 2,500 to City Pharmacy',
  scopes: [{ name: 'payments:write', description: 'Make payments for you', risky: true }],
  resource: 'https://mcp.medibot.local',
  status: 'pending',
  expiresAt: '2026-12-09T10:02:00Z',
  secondsLeft: 95,
  payment: null,
  appointment: null,
}

/** A fake server for GET /api/approvals that answers with whatever `answer` returns at the time. */
function approvalsServer(answer: () => Response) {
  const fetchMock = vi.fn<typeof fetch>(async () => answer())
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

afterEach(() => {
  vi.useRealTimers()
})

describe('ApproveInboxPage', () => {
  it('lists each waiting request with the agent, its exact words, the risky action and the time left', async () => {
    approvalsServer(() =>
      jsonResponse(200, [PAYMENT, { ...PAYMENT, id: 'req-2', bindingMessage: 'Pay LKR 900 to Lab', secondsLeft: 20 }]),
    )
    renderApp('/approve')

    const first = await screen.findByRole('link', { name: /^MediBot asks: Pay LKR 2,500 to City Pharmacy/ })
    expect(first).toHaveAttribute('href', '/approve/req-1')
    expect(first).toHaveTextContent('Make payments for you')
    expect(first).toHaveTextContent('1:35 left')
    expect(screen.getByText('2 requests are waiting for you.')).toBeInTheDocument()
    expect(screen.getByText('0:20 left')).toHaveClass('soon')
  })

  it('says when nothing is waiting', async () => {
    approvalsServer(() => jsonResponse(200, []))
    const { container } = renderApp('/approve')

    expect(await screen.findByText('Nothing is waiting for your approval.')).toBeInTheDocument()
    expect(container.querySelector('.approval-list')).toBeNull()
  })

  it('asks again every 5 seconds, waits while the tab is hidden, and stops when the page closes', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let visibility: DocumentVisibilityState = 'visible'
    const visibilitySpy = vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility)
    let calls = 0
    const fetchMock = approvalsServer(() => {
      calls += 1
      return jsonResponse(200, calls >= 2 ? [PAYMENT] : [])
    })
    const view = renderApp('/approve')
    await screen.findByText('Nothing is waiting for your approval.')

    await act(() => vi.advanceTimersByTimeAsync(REFRESH_MS))
    expect(await screen.findByText('1 request is waiting for you.')).toBeInTheDocument()
    expect(fetchMock).toHaveBeenCalledTimes(2)

    visibility = 'hidden'
    await act(() => vi.advanceTimersByTimeAsync(REFRESH_MS * 3))
    expect(fetchMock).toHaveBeenCalledTimes(2)
    visibility = 'visible'
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'))
    })
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(3))

    view.unmount()
    await act(() => vi.advanceTimersByTimeAsync(REFRESH_MS * 3))
    expect(fetchMock).toHaveBeenCalledTimes(3)
    visibilitySpy.mockRestore()
  })

  it('counts down from what the server said, by the phone\'s steady clock', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    approvalsServer(() => jsonResponse(200, [PAYMENT]))
    renderApp('/approve')
    expect(await screen.findByText('1:35 left')).toBeInTheDocument()

    await act(() => vi.advanceTimersByTimeAsync(3000))

    expect(screen.getByText(/1:3[12] left/)).toBeInTheDocument()
  })

  it('keeps the list when a refresh fails, and sends a logged-out user to log in and back', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let calls = 0
    approvalsServer(() => {
      calls += 1
      return calls === 1
        ? jsonResponse(200, [PAYMENT])
        : calls === 2
          ? jsonResponse(500, { status: 500 })
          : jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' })
    })
    renderApp('/approve')
    await screen.findByRole('link', { name: /MediBot asks/ })

    await act(() => vi.advanceTimersByTimeAsync(REFRESH_MS))
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /MediBot asks/ })).toBeInTheDocument()

    await act(() => vi.advanceTimersByTimeAsync(REFRESH_MS))
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login?next=%2Fapprove'))
  })
})
