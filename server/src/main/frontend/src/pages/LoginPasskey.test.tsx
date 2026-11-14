import { screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { goToServerPage } from '../navigation.ts'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'
import { domError, installWebAuthn } from '../test/webauthn.ts'

vi.mock('../navigation.ts', () => ({ goToServerPage: vi.fn() }))

const ACCOUNT = { email: 'kasun@example.com', authTime: '2026-11-24T10:00:00Z', loginMethod: 'passkey' }
const OPTIONS = { challenge: 'AQID', rpId: 'localhost', userVerification: 'required' }

describe('LoginPage passkey sign-in', () => {
  beforeEach(() => {
    vi.mocked(goToServerPage).mockClear()
  })

  it('signs in with a passkey and goes to the account', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockResolvedValue(webauthn.credential({ id: 'cred' }))
    const fetchMock = mockFetch(
      jsonResponse(200, OPTIONS),
      jsonResponse(200, { next: '/account' }),
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, []),
    )
    const { user } = renderApp('/login')

    await user.click(screen.getByRole('button', { name: 'Sign in with a passkey' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/passkey/login/start')
    expect(fetchMock.mock.calls[1]![0]).toBe('/api/auth/passkey/login/finish')
    expect(webauthn.credentials.get).toHaveBeenCalledWith(
      expect.not.objectContaining({ mediation: 'conditional' }),
    )
  })

  it('goes back to /authorize with a full page load', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockResolvedValue(webauthn.credential({ id: 'cred' }))
    const next = '/authorize?response_type=code&client_id=test-app'
    mockFetch(jsonResponse(200, OPTIONS), jsonResponse(200, { next }))
    const { user } = renderApp('/login')

    await user.click(screen.getByRole('button', { name: 'Sign in with a passkey' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith(next))
  })

  it('shows the one refusal message', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockResolvedValue(webauthn.credential({ id: 'cred' }))
    mockFetch(
      jsonResponse(200, OPTIONS),
      jsonResponse(401, { status: 401, code: 'passkey_failed', detail: 'Passkey sign-in failed' }),
    )
    const { user } = renderApp('/login')

    await user.click(screen.getByRole('button', { name: 'Sign in with a passkey' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Passkey sign-in failed')
    expect(screen.getByRole('button', { name: 'Sign in with a passkey' })).toBeEnabled()
  })

  it('says nothing when the user cancels', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockRejectedValue(domError('NotAllowedError'))
    mockFetch(jsonResponse(200, OPTIONS))
    const { user } = renderApp('/login')

    await user.click(screen.getByRole('button', { name: 'Sign in with a passkey' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in with a passkey' })).toBeEnabled())
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('offers passkeys in the email autofill and stops when the page closes', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn({ autofill: true })
    let signal: AbortSignal | undefined
    webauthn.credentials.get.mockImplementation((request: CredentialRequestOptions) => {
      signal = request.signal ?? undefined
      return new Promise(() => {})
    })
    mockFetch(jsonResponse(200, OPTIONS))
    const { unmount } = renderApp('/login')

    await waitFor(() => expect(webauthn.credentials.get).toHaveBeenCalledTimes(1))
    expect(webauthn.credentials.get).toHaveBeenCalledWith(expect.objectContaining({ mediation: 'conditional' }))
    expect(screen.getByLabelText('Email')).toHaveAttribute('autocomplete', 'username webauthn')
    expect(signal?.aborted).toBe(false)

    unmount()

    expect(signal?.aborted).toBe(true)
  })

  it('stops the autofill request when the button is used', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn({ autofill: true })
    const signals: (AbortSignal | undefined)[] = []
    webauthn.credentials.get.mockImplementationOnce((request: CredentialRequestOptions) => {
      signals.push(request.signal ?? undefined)
      return new Promise(() => {})
    })
    webauthn.credentials.get.mockResolvedValueOnce(webauthn.credential({ id: 'cred' }))
    mockFetch(
      jsonResponse(200, OPTIONS),
      jsonResponse(200, OPTIONS),
      jsonResponse(200, { next: '/account' }),
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, []),
    )
    const { user } = renderApp('/login')
    await waitFor(() => expect(webauthn.credentials.get).toHaveBeenCalledTimes(1))

    await user.click(screen.getByRole('button', { name: 'Sign in with a passkey' }))

    expect(signals[0]?.aborted).toBe(true)
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
  })

  it('has no passkey button in a browser without passkeys', () => {
    renderApp('/login')

    expect(screen.queryByRole('button', { name: 'Sign in with a passkey' })).not.toBeInTheDocument()
  })
})
