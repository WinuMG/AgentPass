import { screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { goToServerPage } from '../navigation.ts'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

vi.mock('../navigation.ts', () => ({ goToServerPage: vi.fn() }))

describe('LoginPage', () => {
  beforeEach(() => {
    vi.mocked(goToServerPage).mockClear()
  })

  it('goes back to /authorize with a full page load after login', async () => {
    giveCsrfCookie()
    const next = '/authorize?response_type=code&client_id=test-app&state=xyz'
    mockFetch(jsonResponse(200, { next }))
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith(next))
  })

  it('from the admin console: sends to=console and follows the console address the server answers with', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(jsonResponse(200, { next: 'http://localhost:5174' }))
    const { user } = renderApp('/login?to=console')

    expect(screen.getByRole('status')).toHaveTextContent('Log in to open the admin console')
    await user.type(screen.getByLabelText('Email'), 'admin@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith('http://localhost:5174'))
    expect(JSON.parse(fetchMock.mock.calls[0]![1]!.body as string)).toEqual({
      email: 'admin@example.com',
      password: 'correct horse battery',
      to: 'console',
    })
  })

  it('from the admin console: keeps to=console on the way to the 2-step page', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(200, { next: '/mfa' }))
    const { user } = renderApp('/login?to=console')

    await user.type(screen.getByLabelText('Email'), 'admin@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/mfa?to=console'))
  })

  it('never follows another site unless the login came from the console', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(200, { next: 'https://evil.example/' }))
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
    expect(goToServerPage).not.toHaveBeenCalled()
  })

  it('says the account was created after sign-up', () => {
    renderApp('/login?registered')

    expect(screen.getByRole('status')).toHaveTextContent('Account created, please log in')
  })

  it('logs in and goes to the page the server names', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, { next: '/account' }),
      jsonResponse(200, { email: 'kasun@example.com', authTime: '2026-11-09T10:00:00Z', loginMethod: 'password' }),
    )
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/login')
    expect(JSON.parse(fetchMock.mock.calls[0]![1]!.body as string)).toEqual({
      email: 'kasun@example.com',
      password: 'correct horse battery',
    })
  })

  it('shows the server message on a wrong password and clears the password field', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(401, { status: 401, code: 'invalid_credentials', detail: 'Email or password is wrong' }))
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'wrong password')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Email or password is wrong')
    expect(screen.getByLabelText('Password')).toHaveValue('')
    expect(screen.getByLabelText('Email')).toHaveValue('kasun@example.com')
  })

  it('shows and hides the password', async () => {
    const { user } = renderApp('/login')
    const password = screen.getByLabelText('Password')
    expect(password).toHaveAttribute('type', 'password')

    await user.click(screen.getByRole('button', { name: 'Show password' }))
    expect(password).toHaveAttribute('type', 'text')

    await user.click(screen.getByRole('button', { name: 'Hide password' }))
    expect(password).toHaveAttribute('type', 'password')
  })

  it('shows the rate-limit message', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(429, { status: 429, code: 'too_many_attempts', detail: 'Too many attempts, try again later' }))
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'anything')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Too many attempts, try again later')
  })

  it('never follows a "next" that points to another website', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, { next: '//evil.example/steal' }),
      jsonResponse(200, { email: 'kasun@example.com', authTime: '2026-11-09T10:00:00Z', loginMethod: 'password' }),
    )
    const { user } = renderApp('/login')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'correct horse battery')
    await user.click(screen.getByRole('button', { name: 'Log in' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account'))
  })
})
