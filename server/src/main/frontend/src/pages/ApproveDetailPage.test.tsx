import { act, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { Approval } from '../api/approvals.ts'
import { giveCsrfCookie, jsonResponse, renderApp } from '../test/helpers.tsx'
import { domError, installWebAuthn } from '../test/webauthn.ts'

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
const OPTIONS = { challenge: 'AQID', rpId: 'localhost', userVerification: 'required' }

interface Call {
  method: string
  path: string
  body: unknown
}

/** A fake server: each request goes to `handler`; all calls are recorded. */
function server(handler: (call: Call) => Response) {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input, init) => {
      const call = {
        method: init?.method ?? 'GET',
        path: String(input),
        body: typeof init?.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined,
      }
      calls.push(call)
      return handler(call)
    }),
  )
  return calls
}

describe('ApproveDetailPage', () => {
  it('shows who asks, their exact words, the permission, the API and the time left', async () => {
    server(() => jsonResponse(200, PAYMENT))
    renderApp('/approve/req-1')

    expect(await screen.findByText('Pay LKR 2,500 to City Pharmacy')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('MediBot asks for your approval')
    expect(screen.getByText('payments:write')).toBeInTheDocument()
    expect(screen.getByText(/Make payments for you/)).toBeInTheDocument()
    expect(screen.getByText('needs your OK')).toBeInTheDocument()
    expect(screen.getByText('https://mcp.medibot.local')).toBeInTheDocument()
    expect(screen.getByText('1:35 left')).toBeInTheDocument()
  })

  it('shows the exact payment the token will carry, when the agent named one', async () => {
    server(() =>
      jsonResponse(200, {
        ...PAYMENT,
        payment: { orderId: 'ord-7f3a', amount: 2500, currency: 'LKR', payee: 'City Pharmacy' },
      }),
    )
    renderApp('/approve/req-1')

    expect(await screen.findByText('LKR 2,500')).toHaveClass('amount')
    expect(screen.getByText('City Pharmacy').parentElement).toHaveTextContent(/^to City Pharmacy$/)
    expect(screen.getByText('Order number').parentElement).toHaveTextContent('ord-7f3a')
    // The agent's own sentence stays readable too.
    expect(screen.getByText('In its own words').parentElement).toHaveTextContent('Pay LKR 2,500 to City Pharmacy')
  })

  it('shows the exact doctor and the clinic\'s own time of a booking, also on a phone in another time zone', async () => {
    server(() =>
      jsonResponse(200, {
        ...PAYMENT,
        bindingMessage: 'Book Dr. Anil Perera on 11 Jan 2027 at 23:30',
        scopes: [{ name: 'appointments:book', description: 'Book appointments', risky: true }],
        appointment: { doctor: 'Dr. Anil Perera', startsAt: '2027-01-11T23:30:00+05:30' },
      }),
    )
    renderApp('/approve/req-1')

    expect(await screen.findByText('Dr. Anil Perera')).toHaveClass('booking-doctor')
    expect(screen.getByText('23:30')).toHaveClass('amount')
    expect(screen.getByText('Monday, 11 January 2027').parentElement).toHaveTextContent(/^on Monday, 11 January 2027$/)
    expect(screen.getByText('Time zone').parentElement).toHaveTextContent("The clinic's own time (UTC+05:30)")
    expect(screen.getByText('In its own words').parentElement).toHaveTextContent(
      'Book Dr. Anil Perera on 11 Jan 2027 at 23:30',
    )
    expect(screen.queryByText('Order number')).not.toBeInTheDocument()
  })

  it('never rounds an amount or shortens a payee', async () => {
    const payee = 'The Very Long Name Of A Pharmacy And Medical Supply Company In Colombo Seven'
    server(() =>
      jsonResponse(200, { ...PAYMENT, payment: { orderId: 'ord-1', amount: 1234567, currency: 'LKR', payee } }),
    )
    renderApp('/approve/req-1')

    expect(await screen.findByText('LKR 1,234,567')).toBeInTheDocument()
    expect(screen.getByText(payee)).toBeInTheDocument()
  })

  it('says once a minute, half a minute and ten seconds are left, and not every second', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    try {
      server(() => jsonResponse(200, { ...PAYMENT, secondsLeft: 62 }))
      renderApp('/approve/req-1')
      const spoken = await screen.findByRole('status')
      expect(spoken).toBeEmptyDOMElement()

      await act(() => vi.advanceTimersByTimeAsync(3000))
      expect(spoken).toHaveTextContent('Less than 1 minute left')
      await act(() => vi.advanceTimersByTimeAsync(10_000))
      expect(spoken).toHaveTextContent('Less than 1 minute left')
      await act(() => vi.advanceTimersByTimeAsync(20_000))
      expect(spoken).toHaveTextContent('Less than 30 seconds left')
      await act(() => vi.advanceTimersByTimeAsync(20_000))
      expect(spoken).toHaveTextContent('Less than 10 seconds left')
      await act(() => vi.advanceTimersByTimeAsync(12_000))
      expect(within(screen.getByRole('alert')).getByRole('heading', { name: 'Too late' })).toBeInTheDocument()
      expect(screen.queryByRole('button')).not.toBeInTheDocument()
    } finally {
      vi.useRealTimers()
    }
  })

  it('offers another try when the request could not be loaded', async () => {
    let broken = true
    server(() => (broken ? jsonResponse(500, { status: 500, detail: 'Something went wrong' }) : jsonResponse(200, PAYMENT)))
    const { user } = renderApp('/approve/req-1')

    await screen.findByRole('alert')
    broken = false
    await user.click(screen.getByRole('button', { name: 'Try again' }))

    expect(await screen.findByRole('button', { name: 'Deny' })).toBeInTheDocument()
  })

  it('shows no payment row when the agent named none', async () => {
    server(() => jsonResponse(200, PAYMENT))
    renderApp('/approve/req-1')

    await screen.findByText('Pay LKR 2,500 to City Pharmacy')
    expect(screen.queryByText('Order number')).not.toBeInTheDocument()
    expect(document.querySelector('.amount')).toBeNull()
  })

  it('shows the agent\'s words as plain text, never as HTML', async () => {
    server(() => jsonResponse(200, { ...PAYMENT, bindingMessage: '<img src=x onerror=alert(1)>Pay' }))
    const { container } = renderApp('/approve/req-1')

    expect(await screen.findByText('<img src=x onerror=alert(1)>Pay')).toBeInTheDocument()
    expect(container.querySelector('img')).toBeNull()
  })

  it('approves only after the passkey confirms it is the user', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockResolvedValue(webauthn.credential({ id: 'cred' }))
    const calls = server((call) => {
      if (call.path === '/api/auth/passkey/confirm/start') {
        return jsonResponse(200, OPTIONS)
      }
      if (call.path === '/api/auth/passkey/confirm/finish') {
        return jsonResponse(204)
      }
      if (call.method === 'POST') {
        return jsonResponse(200, { status: 'approved' })
      }
      return jsonResponse(200, PAYMENT)
    })
    const { user } = renderApp('/approve/req-1')

    await user.click(await screen.findByRole('button', { name: 'Approve with passkey' }))

    expect(await screen.findByRole('heading', { name: 'Approved' })).toHaveFocus()
    expect(screen.getByText('MediBot can now do this one thing, and only this.')).toBeInTheDocument()
    expect(calls.map((call) => `${call.method} ${call.path}`)).toEqual([
      'GET /api/approvals/req-1',
      'POST /api/auth/passkey/confirm/start',
      'POST /api/auth/passkey/confirm/finish',
      'POST /api/approvals/req-1',
    ])
    expect(calls[3]!.body).toEqual({ decision: 'approve' })
    expect(webauthn.credentials.get).toHaveBeenCalledWith(
      expect.objectContaining({ publicKey: expect.objectContaining({ challenge: 'AQID' }) }),
    )
  })

  it('denies with one tap and no passkey', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    const calls = server((call) =>
      call.method === 'POST' ? jsonResponse(200, { status: 'denied' }) : jsonResponse(200, PAYMENT),
    )
    const { user } = renderApp('/approve/req-1')

    await user.click(await screen.findByRole('button', { name: 'Deny' }))

    expect(await screen.findByRole('heading', { name: 'Denied' })).toBeInTheDocument()
    expect(calls.at(-1)!.body).toEqual({ decision: 'deny' })
    expect(webauthn.credentials.get).not.toHaveBeenCalled()
  })

  it('stays quiet when the passkey prompt is closed, and nothing is sent', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockRejectedValue(domError('NotAllowedError'))
    const calls = server((call) =>
      call.path.includes('confirm/start') ? jsonResponse(200, OPTIONS) : jsonResponse(200, PAYMENT),
    )
    const { user } = renderApp('/approve/req-1')

    await user.click(await screen.findByRole('button', { name: 'Approve with passkey' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Approve with passkey' })).toBeEnabled())
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(calls.some((call) => call.path === '/api/approvals/req-1' && call.method === 'POST')).toBe(false)
  })

  it('explains how to approve when the account has no passkey, and still allows Deny', async () => {
    giveCsrfCookie()
    installWebAuthn()
    server((call) =>
      call.path.includes('confirm/start')
        ? jsonResponse(409, { status: 409, code: 'no_passkey', detail: 'Add a passkey to your account first' })
        : jsonResponse(200, PAYMENT),
    )
    const { user } = renderApp('/approve/req-1')

    await user.click(await screen.findByRole('button', { name: 'Approve with passkey' }))

    expect(await screen.findByText(/your account has none yet/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Add a passkey' })).toHaveAttribute('href', '/account')
    expect(screen.getByRole('button', { name: 'Approve with passkey' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Deny' })).toBeEnabled()
  })

  it('shows a request that ended or was decided elsewhere, without buttons', async () => {
    server(() => jsonResponse(404, { status: 404, code: 'not_found', detail: 'This request has ended' }))
    const gone = renderApp('/approve/req-1')
    expect(await screen.findByText(/This request has ended or no longer exists/)).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
    gone.unmount()

    server(() => jsonResponse(200, { ...PAYMENT, status: 'approved' }))
    renderApp('/approve/req-1')
    expect(await screen.findByText('You approved this.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Approve/ })).not.toBeInTheDocument()
  })

  it('shows an ended request as ended', async () => {
    server(() => jsonResponse(200, { ...PAYMENT, secondsLeft: 0 }))
    renderApp('/approve/req-1')

    expect(await screen.findByText(/This request has ended. MediBot has to ask again./)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Approve/ })).not.toBeInTheDocument()
  })

  it('sends a logged-out user to log in and back to this request', async () => {
    server(() => jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' }))
    renderApp('/approve/req-1')

    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent('/login?next=%2Fapprove%2Freq-1'),
    )
  })
})
