import { fireEvent, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { Call } from '../test/helpers.tsx'
import { app, OPTIONS } from '../test/apps.ts'
import { fakeServer, giveCsrfCookie, jsonResponse, renderApp } from '../test/helpers.tsx'

const SECRET = 'Zx9-only-shown-once-secret-value-1234567890ab'

/** Options and the app list answer normally; POST /admin/api/clients goes to the handler. */
function server(onCreate: (call: Call) => Response | Promise<Response>) {
  giveCsrfCookie()
  return fakeServer((call) => {
    if (call.path === '/admin/api/clients/options') {
      return jsonResponse(200, OPTIONS)
    }
    if (call.method === 'POST' && call.path === '/admin/api/clients') {
      return onCreate(call)
    }
    return jsonResponse(200, [])
  })
}

const created = (overrides = {}) => jsonResponse(201, { client: app(overrides), clientSecret: SECRET })

async function openForm() {
  const view = renderApp('/apps/new')
  await screen.findByLabelText('Name')
  return view
}

describe('New app', () => {
  it('sends trimmed redirect URIs and only the ticked boxes', async () => {
    const calls = server(() => created())
    const { user } = await openForm()

    await user.type(screen.getByLabelText('Client id (optional)'), 'demo-app')
    await user.type(screen.getByLabelText('Name'), '  Demo app ')
    fireEvent.change(screen.getByLabelText('Redirect URIs'), {
      target: { value: '  http://localhost:3000/callback  \n\n   https://app.example.com/cb \n' },
    })
    await user.click(screen.getByRole('checkbox', { name: /^email/ }))
    await user.click(screen.getByRole('checkbox', { name: /^openid/ }))
    await user.click(screen.getByRole('checkbox', { name: 'refresh_token' }))
    await user.click(screen.getByRole('button', { name: 'Create app' }))

    await screen.findByRole('heading', { name: /Copy this secret now/ })
    const post = calls.find((call) => call.method === 'POST')!
    expect(post.body).toEqual({
      id: 'demo-app',
      type: 'confidential',
      name: 'Demo app',
      redirectUris: ['http://localhost:3000/callback', 'https://app.example.com/cb'],
      allowedScopes: ['openid', 'email'],
      grantTypes: ['authorization_code', 'refresh_token'],
      requirePkce: true,
    })
  })

  it('makes a client id from the name when none is given', async () => {
    const calls = server(() => created())
    const { user } = await openForm()

    await user.type(screen.getByLabelText('Name'), 'My Demo App!')
    await user.click(screen.getByRole('button', { name: 'Create app' }))

    await waitFor(() => expect(calls.some((call) => call.method === 'POST')).toBe(true))
    expect((calls.find((call) => call.method === 'POST')!.body as { id: string }).id).toMatch(
      /^my-demo-app-[0-9a-f]{6}$/,
    )
  })

  it('shows server errors next to the right fields, with the textarea line, and focuses the first', async () => {
    server(() =>
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Some fields are not valid',
        errors: {
          'redirectUris[1]': 'Must use https (plain http only for localhost)',
          allowedScopes: 'At least one scope',
          name: 'At most 200 characters',
        },
      }),
    )
    const { user } = await openForm()
    await user.type(screen.getByLabelText('Name'), 'Demo')
    fireEvent.change(screen.getByLabelText('Redirect URIs'), {
      target: { value: 'http://localhost:3000/cb\n\nhttp://evil.example/cb' },
    })

    await user.click(screen.getByRole('button', { name: 'Create app' }))

    const name = screen.getByLabelText('Name')
    await waitFor(() => expect(name).toHaveFocus())
    expect(name).toHaveAttribute('aria-invalid', 'true')
    expect(name).toHaveAccessibleDescription(/At most 200 characters/)
    const uris = screen.getByLabelText('Redirect URIs')
    expect(uris).toHaveAttribute('aria-invalid', 'true')
    expect(uris).toHaveAccessibleDescription(/Line 3: Must use https/)
    expect(screen.getByRole('group', { name: 'Allowed scopes' })).toHaveAccessibleDescription('At least one scope')
    expect(screen.getByRole('alert')).toHaveTextContent('Some fields need a change.')
  })

  it('puts "already exists" on the client id field', async () => {
    server(() =>
      jsonResponse(409, { status: 409, code: 'client_exists', detail: 'An app with this id already exists' }),
    )
    const { user } = await openForm()
    await user.type(screen.getByLabelText('Client id (optional)'), 'demo-app')
    await user.type(screen.getByLabelText('Name'), 'Demo')

    await user.click(screen.getByRole('button', { name: 'Create app' }))

    const id = screen.getByLabelText('Client id (optional)')
    await waitFor(() => expect(id).toHaveFocus())
    expect(id).toHaveAttribute('aria-invalid', 'true')
    expect(id).toHaveAccessibleDescription(/An app with this id already exists/)
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('a public app: PKCE locked on, no client_credentials, and no secret box', async () => {
    const calls = server(() => jsonResponse(201, { client: app({ id: 'spa', type: 'public' }) }))
    const { user } = await openForm()

    await user.click(screen.getByRole('checkbox', { name: /Require PKCE/ }))
    expect(screen.getByText(/Only for confidential apps that send an OpenID nonce/)).toBeInTheDocument()
    await user.click(screen.getByRole('radio', { name: /Public/ }))

    const pkce = screen.getByRole('checkbox', { name: /Require PKCE/ })
    expect(pkce).toBeChecked()
    expect(pkce).toBeDisabled()
    expect(screen.queryByText(/Only for confidential apps that send/)).not.toBeInTheDocument()
    expect(screen.getByRole('checkbox', { name: /client_credentials/ })).toBeDisabled()

    await user.type(screen.getByLabelText('Name'), 'SPA')
    await user.click(screen.getByRole('button', { name: 'Create app' }))

    expect(await screen.findByRole('heading', { name: 'Created' })).toBeInTheDocument()
    expect(screen.queryByText(/Copy this secret now/)).not.toBeInTheDocument()
    expect(calls.find((call) => call.method === 'POST')!.body).toMatchObject({ type: 'public', requirePkce: true })
  })

  it('sends Require PKCE off only for a confidential app when it is unticked', async () => {
    const calls = server(() => created({ requirePkce: false }))
    const { user } = await openForm()

    await user.type(screen.getByLabelText('Name'), 'Conformance')
    await user.click(screen.getByRole('checkbox', { name: /Require PKCE/ }))
    await user.click(screen.getByRole('button', { name: 'Create app' }))

    await screen.findByRole('heading', { name: /Copy this secret now/ })
    expect(calls.find((call) => call.method === 'POST')!.body).toMatchObject({ requirePkce: false })
  })

  it('never sends the form twice', async () => {
    let answer: (response: Response) => void = () => {}
    const calls = server(() => new Promise<Response>((resolve) => (answer = resolve)))
    const { user } = await openForm()
    await user.type(screen.getByLabelText('Name'), 'Demo')
    const submit = screen.getByRole('button', { name: 'Create app' })

    await user.click(submit)
    await user.click(screen.getByRole('button', { name: 'Saving…' }))
    fireEvent.submit(submit.closest('form')!)

    expect(calls.filter((call) => call.method === 'POST')).toHaveLength(1)
    answer(created())
    await screen.findByRole('heading', { name: /Copy this secret now/ })
  })
})

describe('SecretOnce after creating an app', () => {
  async function createApp() {
    server(() => created())
    const view = renderApp('/apps/new')
    await view.user.type(await screen.findByLabelText('Name'), 'Demo app')
    await view.user.click(screen.getByRole('button', { name: 'Create app' }))
    await screen.findByRole('heading', { name: /Copy this secret now/ })
    return view
  }

  it('shows the secret with the client id, in a read-only field', async () => {
    await createApp()

    const field = screen.getByLabelText('Secret')
    expect(field).toHaveValue(SECRET)
    expect(field).toHaveAttribute('readonly')
    expect(field).toHaveAttribute('autocomplete', 'off')
    expect(screen.getByText('demo-app')).toBeInTheDocument()
  })

  it('copies the secret', async () => {
    const { user } = await createApp()
    const writeText = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue(undefined)

    await user.click(screen.getByRole('button', { name: 'Copy' }))

    expect(writeText).toHaveBeenCalledWith(SECRET)
    expect(await screen.findByText('Copied')).toBeInTheDocument()
  })

  it('falls back to selecting the text when the clipboard is not allowed', async () => {
    const { user } = await createApp()
    vi.spyOn(navigator.clipboard, 'writeText').mockRejectedValue(new DOMException('denied', 'NotAllowedError'))

    await user.click(screen.getByRole('button', { name: 'Copy' }))

    expect(await screen.findByText(/Press Ctrl\+C/)).toBeInTheDocument()
    const field = screen.getByLabelText<HTMLInputElement>('Secret')
    expect(field).toHaveFocus()
    expect([field.selectionStart, field.selectionEnd]).toEqual([0, SECRET.length])
  })

  it('asks before the tab closes while the secret is shown', async () => {
    const { user } = await createApp()
    const leaving = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(leaving)
    expect(leaving.defaultPrevented).toBe(true)

    await user.click(screen.getByRole('button', { name: 'I have saved it' }))

    const later = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(later)
    expect(later.defaultPrevented).toBe(false)
  })

  it('forgets the secret after "I have saved it" and never stores it anywhere', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem')
    const pushState = vi.spyOn(window.history, 'pushState')
    const replaceState = vi.spyOn(window.history, 'replaceState')
    const log = vi.spyOn(console, 'log')
    const { user } = await createApp()

    await user.click(screen.getByRole('button', { name: 'I have saved it' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/apps'))
    expect(document.body.innerHTML).not.toContain(SECRET)
    expect(screen.getByTestId('location').dataset.state).not.toContain(SECRET)
    for (const spy of [setItem, pushState, replaceState, log]) {
      expect(JSON.stringify(spy.mock.calls)).not.toContain(SECRET)
    }
  })
})
