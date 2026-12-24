import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'
import { domError, installWebAuthn } from '../test/webauthn.ts'

const ACCOUNT = { email: 'kasun@example.com', authTime: '2026-11-23T10:00:00Z', loginMethod: 'password' }
const LAPTOP = { id: 'p1', name: 'Laptop', createdAt: '2026-11-23T10:00:00Z', lastUsedAt: null, backedUp: true }
const PHONE = { id: 'p2', name: 'Phone', createdAt: '2026-11-23T11:00:00Z', lastUsedAt: null, backedUp: false }

describe('AccountPage passkeys', () => {
  it('lists the passkeys of the account', async () => {
    installWebAuthn()
    mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, [LAPTOP]))

    renderApp('/account')

    const item = (await screen.findByText('Laptop')).closest('li')!
    expect(within(item).getByText(/synced/)).toBeInTheDocument()
    expect(within(item).getByRole('button', { name: 'Remove Laptop' })).toBeInTheDocument()
  })

  it('adds a passkey and refreshes the list', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.create.mockResolvedValue(webauthn.credential({ id: 'new' }))
    const fetchMock = mockFetch(
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, []),
      jsonResponse(200, { challenge: 'AQID', user: { id: 'BAUG' } }),
      jsonResponse(201, PHONE),
      jsonResponse(200, [PHONE]),
    )
    const { user } = renderApp('/account')
    await screen.findByText(/No passkeys yet/)

    await user.type(screen.getByLabelText('Name (optional)'), 'Phone')
    await user.click(screen.getByRole('button', { name: 'Add a passkey' }))

    expect(await screen.findByRole('status')).toHaveTextContent('Passkey "Phone" added')
    expect(await screen.findByText('Phone')).toBeInTheDocument()
    expect(JSON.parse(fetchMock.mock.calls[3]![1]!.body as string)).toMatchObject({ name: 'Phone' })
    expect(screen.getByLabelText('Name (optional)')).toHaveValue('')
  })

  it('asks to log in again when the login is too old', async () => {
    giveCsrfCookie()
    installWebAuthn()
    mockFetch(
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, []),
      jsonResponse(403, { status: 403, code: 'reauth_required', detail: 'Please log in again' }),
    )
    const { user } = renderApp('/account')
    await screen.findByText(/No passkeys yet/)

    await user.click(screen.getByRole('button', { name: 'Add a passkey' }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('For your security, please log in again to add a passkey.')
    expect(within(alert).getByRole('link', { name: 'Log in again' })).toHaveAttribute('href', '/login?reauth')
  })

  it('says nothing when the user cancels the device prompt', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.create.mockRejectedValue(domError('NotAllowedError'))
    mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, []), jsonResponse(200, { challenge: 'AQID' }))
    const { user } = renderApp('/account')
    await screen.findByText(/No passkeys yet/)

    await user.click(screen.getByRole('button', { name: 'Add a passkey' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Add a passkey' })).toBeEnabled())
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('removes a passkey after confirmation', async () => {
    giveCsrfCookie()
    installWebAuthn()
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    const fetchMock = mockFetch(
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, [LAPTOP, PHONE]),
      jsonResponse(204),
      jsonResponse(200, [PHONE]),
    )
    const { user } = renderApp('/account')
    const laptop = (await screen.findByText('Laptop')).closest('li')!

    await user.click(within(laptop).getByRole('button', { name: 'Remove Laptop' }))

    expect(await screen.findByRole('status')).toHaveTextContent('Passkey "Laptop" removed')
    expect(screen.queryByText('Laptop')).not.toBeInTheDocument()
    expect(fetchMock.mock.calls[2]![0]).toBe('/api/account/passkeys/p1')
    expect(fetchMock.mock.calls[2]![1]!.method).toBe('DELETE')
  })

  it('shows why the last passkey cannot be removed', async () => {
    giveCsrfCookie()
    installWebAuthn()
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    mockFetch(
      jsonResponse(200, ACCOUNT),
      jsonResponse(200, [LAPTOP]),
      jsonResponse(409, { status: 409, code: 'last_login_method', detail: 'This is your only way to log in' }),
    )
    const { user } = renderApp('/account')

    await user.click(await screen.findByRole('button', { name: 'Remove Laptop' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('This is your only way to log in')
  })

  it('hides the add button in a browser without passkeys', async () => {
    mockFetch(jsonResponse(200, ACCOUNT), jsonResponse(200, []))

    renderApp('/account')

    await screen.findByText(/No passkeys yet/)
    expect(screen.queryByRole('button', { name: 'Add a passkey' })).not.toBeInTheDocument()
  })
})
