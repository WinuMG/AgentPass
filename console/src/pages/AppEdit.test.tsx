import { fireEvent, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { ClientView } from '../api/clients.ts'
import type { Call } from '../test/helpers.tsx'
import { app, OPTIONS } from '../test/apps.ts'
import { fakeServer, giveCsrfCookie, jsonResponse, renderApp } from '../test/helpers.tsx'

const NEW_SECRET = 'new-secret-only-shown-once-0123456789abcdefgh'

/** GET options and GET the app answer normally; everything else goes to the handler. */
function server(current: ClientView, handler: (call: Call) => Response | Promise<Response> = () => jsonResponse(500)) {
  giveCsrfCookie()
  return fakeServer((call) => {
    if (call.path === '/admin/api/clients/options') {
      return jsonResponse(200, OPTIONS)
    }
    if (call.method === 'GET' && call.path === `/admin/api/clients/${current.id}`) {
      return jsonResponse(200, current)
    }
    return handler(call)
  })
}

async function openEdit(id = 'demo-app') {
  const view = renderApp(`/apps/${id}/edit`)
  await screen.findByLabelText('Name')
  return view
}

describe('Edit app', () => {
  it('shows id and type as read-only text, and the saved values in the form', async () => {
    server(app())
    await openEdit()

    expect(screen.getByRole('heading', { name: 'Edit Demo app' })).toBeInTheDocument()
    expect(screen.queryByLabelText('Client id (optional)')).not.toBeInTheDocument()
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
    expect(screen.getByText('demo-app')).toBeInTheDocument()
    expect(screen.getByText(/cannot change/)).toBeInTheDocument()
    expect(screen.getByLabelText('Name')).toHaveValue('Demo app')
    expect(screen.getByLabelText('Redirect URIs')).toHaveValue(
      'http://localhost:3000/callback\nhttps://app.example.com/cb',
    )
    expect(screen.getByRole('checkbox', { name: /^email/ })).toBeChecked()
    expect(screen.getByRole('checkbox', { name: /^profile/ })).not.toBeChecked()
  })

  it('saves with PUT and never sends the id or type', async () => {
    const calls = server(app(), (call) =>
      call.method === 'PUT' ? jsonResponse(200, app({ allowedScopes: ['openid'] })) : jsonResponse(500),
    )
    const { user } = await openEdit()

    await user.click(screen.getByRole('checkbox', { name: /^email/ }))
    await user.click(screen.getByRole('button', { name: 'Save changes' }))

    expect(await screen.findByRole('status')).toHaveTextContent('Saved.')
    const put = calls.find((call) => call.method === 'PUT')!
    expect(put.path).toBe('/admin/api/clients/demo-app')
    expect(put.body).toEqual({
      name: 'Demo app',
      redirectUris: ['http://localhost:3000/callback', 'https://app.example.com/cb'],
      allowedScopes: ['openid'],
      grantTypes: ['authorization_code', 'refresh_token'],
      requirePkce: true,
    })
  })

  it('shows a field error from the server on save', async () => {
    server(app(), () =>
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Some fields are not valid',
        errors: { grantTypes: 'refresh_token needs authorization_code' },
      }),
    )
    const { user } = await openEdit()
    fireEvent.change(screen.getByLabelText('Redirect URIs'), { target: { value: '' } })

    await user.click(screen.getByRole('button', { name: 'Save changes' }))

    expect(await screen.findByRole('group', { name: 'Grant types' })).toHaveAccessibleDescription(
      'refresh_token needs authorization_code',
    )
    await waitFor(() => expect(screen.getByRole('checkbox', { name: 'authorization_code' })).toHaveFocus())
  })

  it('rotates the secret after "Are you sure?" and shows the new one once', async () => {
    const calls = server(app(), (call) =>
      call.method === 'POST' && call.path === '/admin/api/clients/demo-app/secret'
        ? jsonResponse(200, { client: app(), clientSecret: NEW_SECRET })
        : jsonResponse(500),
    )
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    const { user } = await openEdit()

    await user.click(screen.getByRole('button', { name: 'Rotate secret' }))

    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('The old secret stops working at once'))
    expect(await screen.findByLabelText('Secret')).toHaveValue(NEW_SECRET)
    expect(screen.queryByLabelText('Name')).not.toBeInTheDocument()
    expect(calls.filter((call) => call.path.endsWith('/secret'))).toHaveLength(1)

    await user.click(screen.getByRole('button', { name: 'I have saved it' }))

    expect(screen.queryByLabelText('Secret')).not.toBeInTheDocument()
    expect(document.body.innerHTML).not.toContain(NEW_SECRET)
    expect(screen.getByRole('status')).toHaveTextContent('the old one no longer works')
    expect(screen.getByRole('button', { name: 'Rotate secret' })).toBeInTheDocument()
  })

  it('does not rotate when "Are you sure?" is cancelled', async () => {
    const calls = server(app())
    vi.spyOn(window, 'confirm').mockReturnValue(false)
    const { user } = await openEdit()

    await user.click(screen.getByRole('button', { name: 'Rotate secret' }))

    expect(calls.filter((call) => call.path.endsWith('/secret'))).toHaveLength(0)
  })

  it('a public app has no secret to rotate and keeps PKCE locked on', async () => {
    server(app({ id: 'spa', name: 'SPA', type: 'public', grantTypes: ['authorization_code'] }))
    await openEdit('spa')

    expect(screen.queryByRole('button', { name: 'Rotate secret' })).not.toBeInTheDocument()
    const pkce = screen.getByRole('checkbox', { name: /Require PKCE/ })
    expect(pkce).toBeChecked()
    expect(pkce).toBeDisabled()
    expect(screen.getByRole('checkbox', { name: /client_credentials/ })).toBeDisabled()
  })

  it('says when the app does not exist', async () => {
    server(app({ id: 'other' }), () => jsonResponse(404, { status: 404, code: 'not_found', detail: 'No such app' }))
    renderApp('/apps/missing/edit')

    expect(await screen.findByRole('alert')).toHaveTextContent('No such app.')
  })
})
