import { screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'
import { validateSignup } from './signupValidation.ts'

const PASSWORD = 'correct horse battery'

describe('validateSignup', () => {
  it('accepts a valid form', () => {
    expect(validateSignup({ email: 'kasun@example.com', password: PASSWORD, confirmPassword: PASSWORD })).toEqual({})
  })

  it('applies the same rules as the server', () => {
    expect(validateSignup({ email: '', password: PASSWORD, confirmPassword: PASSWORD }).email).toBe(
      'Enter your email address',
    )
    expect(validateSignup({ email: 'not-an-email', password: PASSWORD, confirmPassword: PASSWORD }).email).toBe(
      'Enter a valid email address',
    )
    expect(validateSignup({ email: 'a@b.lk', password: 'elevenchars', confirmPassword: 'elevenchars' }).password).toBe(
      'Password must be 12 to 128 characters long',
    )
    expect(validateSignup({ email: 'a@b.lk', password: PASSWORD, confirmPassword: 'other' }).confirmPassword).toBe(
      'Passwords do not match',
    )
  })
})

describe('SignupPage', () => {
  it('does not call the server while the form has mistakes', async () => {
    const fetchMock = mockFetch()
    const { user } = renderApp('/signup')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), 'short')
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(screen.getByText('Password must be 12 to 128 characters long')).toBeInTheDocument()
    expect(screen.getByLabelText('Password')).toHaveAttribute('aria-invalid', 'true')
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('creates the account and goes to the login page', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(jsonResponse(201, { email: 'kasun@example.com' }))
    const { user } = renderApp('/signup')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), PASSWORD)
    await user.type(screen.getByLabelText('Confirm password'), PASSWORD)
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login?registered'))
    expect(screen.getByRole('status')).toHaveTextContent('Account created, please log in')
    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/signup')
  })

  it('shows "already registered" next to the email field', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(409, { status: 409, code: 'email_taken', detail: 'This email is already registered' }))
    const { user } = renderApp('/signup')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), PASSWORD)
    await user.type(screen.getByLabelText('Confirm password'), PASSWORD)
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(await screen.findByText('This email is already registered')).toBeInTheDocument()
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true')
  })

  it('says why when too many accounts were made from this address', async () => {
    giveCsrfCookie()
    const detail = 'Too many sign-ups from this address. Please try again in an hour.'
    mockFetch(jsonResponse(429, { status: 429, code: 'too_many_attempts', detail }))
    const { user } = renderApp('/signup')

    await user.type(screen.getByLabelText('Email'), 'kasun@example.com')
    await user.type(screen.getByLabelText('Password'), PASSWORD)
    await user.type(screen.getByLabelText('Confirm password'), PASSWORD)
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(detail)
    expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled()
  })

  it('shows the field errors the server sends', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Please correct the highlighted fields',
        errors: { email: 'Enter a valid email address' },
      }),
    )
    const { user } = renderApp('/signup')

    await user.type(screen.getByLabelText('Email'), 'kasun@example')
    await user.type(screen.getByLabelText('Password'), PASSWORD)
    await user.type(screen.getByLabelText('Confirm password'), PASSWORD)
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(await screen.findByText('Enter a valid email address')).toBeInTheDocument()
  })
})
