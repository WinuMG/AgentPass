import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

const SETUP = { secret: 'ABCD EFGH IJKL MNOP QRST UVWX YZ23 4567', otpauthUri: 'otpauth://totp/AgentPass%3Ak' }
const ACCOUNT = {
  email: 'kasun@example.com',
  authTime: '2026-11-25T10:00:00Z',
  loginMethod: 'password+totp',
  totpEnabled: true,
}

describe('TotpSetupPage', () => {
  it('shows the QR code from a real URL and the key for typing', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(200, SETUP))

    renderApp('/account/totp')

    const qr = await screen.findByRole('img', { name: 'QR code for your authenticator app' })
    expect(qr).toHaveAttribute('src', '/api/account/totp/qr')
    expect(screen.getByText(SETUP.secret)).toBeInTheDocument()
  })

  it('turns it on with the first code and says so on the account page', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, SETUP),
      jsonResponse(200, { totpEnabled: true }),
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, []),
    )
    const { user } = renderApp('/account/totp')

    await user.type(await screen.findByLabelText('Code from the app'), '654321')
    await user.click(screen.getByRole('button', { name: 'Turn on' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/account?totp=on'))
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({ code: '654321' })
    expect(await screen.findByText('2-step verification is on')).toBeInTheDocument()
  })

  it('asks to log in again when the login is too old', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(403, { status: 403, code: 'reauth_required', detail: 'Please log in again' }))

    renderApp('/account/totp')

    const alert = await screen.findByRole('alert')
    expect(within(alert).getByRole('link', { name: 'Log in again' })).toHaveAttribute(
      'href',
      '/login?next=%2Faccount%2Ftotp&reauth',
    )
  })

  it('sends people whose login ended to the login page, and back here afterwards', async () => {
    giveCsrfCookie()
    mockFetch(jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' }))
    renderApp('/account/totp')

    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent('/login?next=%2Faccount%2Ftotp'),
    )
  })

  it('shows a wrong code', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, SETUP),
      jsonResponse(400, { status: 400, code: 'invalid_code', detail: 'That code is not right. Try again.' }),
    )
    const { user } = renderApp('/account/totp')

    await user.type(await screen.findByLabelText('Code from the app'), '000000')
    await user.click(screen.getByRole('button', { name: 'Turn on' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('That code is not right')
  })
})

describe('AccountPage 2-step section', () => {
  it('offers to turn it on when it is off', async () => {
    mockFetch(jsonResponse(200, { ...ACCOUNT, totpEnabled: false }), jsonResponse(200, []))

    renderApp('/account')

    expect(await screen.findByRole('link', { name: 'Turn on' })).toHaveAttribute('href', '/account/totp')
  })

  it('turns it off with a current code', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, []), jsonResponse(204))
    const { user } = renderApp('/account')

    await user.click(await screen.findByRole('button', { name: 'Turn off' }))
    await user.type(screen.getByLabelText('Current code from your app'), '123456')
    await user.click(screen.getByRole('button', { name: 'Turn off 2-step verification' }))

    expect(await screen.findByText('2-step verification is off')).toBeInTheDocument()
    expect(fetchMock.mock.calls[2]![0]).toBe('/api/account/totp/disable')
    expect(await screen.findByRole('link', { name: 'Turn on' })).toBeInTheDocument()
  })
})
