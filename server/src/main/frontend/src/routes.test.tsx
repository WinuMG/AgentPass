import { screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { isAppRoute } from './routes.ts'
import { giveCsrfCookie, jsonResponse, renderApp } from './test/helpers.tsx'

describe('isAppRoute', () => {
  it('knows the app pages, patterns included, and nothing else', () => {
    expect(isAppRoute('/approve')).toBe(true)
    expect(isAppRoute('/approve/abc-123')).toBe(true)
    expect(isAppRoute('/account?totp=on')).toBe(true)
    expect(isAppRoute('/approve/abc/extra')).toBe(false)
    expect(isAppRoute('/authorize?client_id=x')).toBe(false)
  })
})

describe('returning after login', () => {
  /** Logs in with a password; the server says where to go (`next`). */
  async function logInFrom(url: string, next: string) {
    giveCsrfCookie()
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async (input) => {
        const path = String(input)
        if (path === '/api/auth/login') {
          return jsonResponse(200, { next })
        }
        if (path.startsWith('/api/approvals') || path === '/api/account/passkeys') {
          return jsonResponse(200, [])
        }
        return jsonResponse(200, { email: 'kasun@example.com', authTime: '2026-12-09T10:00:00Z' })
      }),
    )
    const { user } = renderApp(url)
    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))
  }

  it('goes back to the page that asked for the login', async () => {
    await logInFrom('/login?next=%2Fapprove%2Freq-1', '/account')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/approve\/req-1$/))
  })

  it('keeps that wish through the 2-step page', async () => {
    await logInFrom('/login?next=%2Fapprove', '/mfa')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/mfa?next=%2Fapprove'))
  })

  it('never goes to another site or a server page from ?next', async () => {
    await logInFrom('/login?next=%2F%2Fevil.example%2Fapprove', '/account')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/account$/))
  })
})
