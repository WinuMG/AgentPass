import { screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { goToServerPage } from '../navigation.ts'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

vi.mock('../navigation.ts', () => ({ goToServerPage: vi.fn() }))

const ACCOUNT = { email: 'kasun@example.com', authTime: '2026-11-25T10:00:00Z', loginMethod: 'password+totp' }

describe('MfaPage', () => {
  beforeEach(() => {
    vi.mocked(goToServerPage).mockClear()
  })

  it('sends the code and goes on to the account', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, { next: '/account' }),
      jsonResponse(200, { ...ACCOUNT, totpEnabled: true }),
      jsonResponse(200, []),
    )
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '123 456')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/mfa/totp')
    expect(JSON.parse(fetchMock.mock.calls[0]![1]!.body as string)).toEqual({ code: '123456' })
  })

  it('goes back to /authorize with a full page load', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(200, { next: '/authorize?client_id=test-app' }))
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '123456')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith('/authorize?client_id=test-app'))
  })

  it('shows a wrong code and clears the box', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(401, { status: 401, code: 'invalid_code', detail: 'That code is not right. Try again.' }))
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '000000')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('That code is not right')
    expect(screen.getByLabelText('Code')).toHaveValue('')
  })

  it('sends the user back to login after too many wrong codes', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(401, { status: 401, code: 'mfa_restart', detail: 'Too many wrong codes.' }))
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '000000')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login?mfa=restart'))
    expect(screen.getByRole('status')).toHaveTextContent('Too many wrong codes. Please log in again.')
  })

  it('sends the user back to login when the step expired', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(401, { status: 401, code: 'mfa_expired', detail: 'Your sign-in expired.' }))
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '123456')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login?mfa=expired'))
  })

  it('checks the format before asking the server', async () => {
    const fetchMock = mockFetch()
    const { user } = renderApp('/mfa')

    await user.type(screen.getByLabelText('Code'), '12a45')
    await user.click(screen.getByRole('button', { name: 'Continue' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Enter the 6-digit code')
    expect(fetchMock).not.toHaveBeenCalled()
  })
})
