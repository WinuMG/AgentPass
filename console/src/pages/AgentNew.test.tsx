import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { Call } from '../test/helpers.tsx'
import { agent, AGENT_OPTIONS } from '../test/agents.ts'
import { account, fakeServer, giveCsrfCookie, jsonResponse, renderApp } from '../test/helpers.tsx'

const SECRET = 'agent-secret-shown-once-0123456789abcdefghijkl'
const KASUN = account({ id: '00000000-0000-0000-0000-000000000002', email: 'kasun@example.com', admin: false })
const NIMAL = account({
  id: '00000000-0000-0000-0000-000000000003',
  email: 'nimal@example.com',
  admin: false,
  disabled: true,
})

/** Options and the user search answer normally; POST /admin/api/agents goes to the handler. */
function server(onRegister: (call: Call) => Response | Promise<Response> = () => created()) {
  giveCsrfCookie()
  return fakeServer((call) => {
    if (call.path === '/admin/api/agents/options') {
      return jsonResponse(200, AGENT_OPTIONS)
    }
    if (call.path === '/admin/api/users') {
      return jsonResponse(200, { items: [KASUN, NIMAL], page: 0, size: 20, total: 2 })
    }
    if (call.method === 'POST' && call.path === '/admin/api/agents') {
      return onRegister(call)
    }
    return jsonResponse(200, [])
  })
}

const created = () => jsonResponse(201, { agent: agent(), clientSecret: SECRET })

async function openForm() {
  const view = renderApp('/agents/new')
  await screen.findByLabelText('Name')
  return view
}

async function pickOwner(user: ReturnType<typeof renderApp>['user']) {
  await user.type(screen.getByLabelText('Owner (search by email)'), 'kas')
  await user.click(await screen.findByRole('button', { name: 'kasun@example.com' }))
}

describe('New agent', () => {
  it('offers risky scopes only from the allowed ones, and unticking an allowed scope clears it', async () => {
    server()
    const { user } = await openForm()
    const risky = () => screen.getByRole('group', { name: /Risky scopes/ })

    expect(within(risky()).queryByRole('checkbox')).not.toBeInTheDocument()
    await user.click(screen.getByRole('checkbox', { name: /^openid/ }))
    expect(within(risky()).queryByRole('checkbox')).not.toBeInTheDocument()

    const allowedPayments = within(screen.getByRole('group', { name: /Allowed scopes/ })).getByRole('checkbox', {
      name: /^payments:write/,
    })
    await user.click(allowedPayments)
    await user.click(within(risky()).getByRole('checkbox', { name: /^payments:write/ }))
    expect(within(risky()).getByRole('checkbox', { name: /^payments:write/ })).toBeChecked()

    await user.click(allowedPayments)
    expect(within(risky()).queryByRole('checkbox', { name: /^payments:write/ })).not.toBeInTheDocument()
    await user.click(allowedPayments)
    expect(within(risky()).getByRole('checkbox', { name: /^payments:write/ })).not.toBeChecked()
  })

  it('searches owners after a pause, cancels older searches, and never lets a disabled account be picked', async () => {
    const calls = server()
    const { user } = await openForm()

    await user.type(screen.getByLabelText('Owner (search by email)'), 'kasun')

    expect(await screen.findByRole('button', { name: 'kasun@example.com' })).toBeEnabled()
    expect(screen.getByRole('button', { name: 'nimal@example.com (disabled)' })).toBeDisabled()
    const searches = calls.filter((call) => call.path === '/admin/api/users')
    expect(searches.map((call) => call.url.searchParams.get('search'))).toEqual(['kasun'])

    await user.click(screen.getByRole('button', { name: 'kasun@example.com' }))
    expect(screen.getByText('kasun@example.com')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Change' })).toBeInTheDocument()
  })

  it('registers with the chosen values and shows the secret once', async () => {
    const calls = server()
    const { user } = await openForm()

    await user.type(screen.getByLabelText('Name'), ' MediBot ')
    await pickOwner(user)
    const allowed = screen.getByRole('group', { name: /Allowed scopes/ })
    await user.click(within(allowed).getByRole('checkbox', { name: /^payments:write/ }))
    await user.click(within(allowed).getByRole('checkbox', { name: /^openid/ }))
    await user.click(within(allowed).getByRole('checkbox', { name: /^doctors:read/ }))
    await user.click(
      within(screen.getByRole('group', { name: /Risky scopes/ })).getByRole('checkbox', { name: /^payments:write/ }),
    )
    fireEvent.change(screen.getByLabelText('Redirect URIs'), { target: { value: ' http://localhost:3000/callback \n' } })
    fireEvent.change(screen.getByLabelText('API resources'), { target: { value: '\n https://mcp.medibot.local \n' } })
    fireEvent.change(screen.getByLabelText('Permission ends on'), { target: { value: '2026-12-31' } })
    await user.click(screen.getByRole('button', { name: 'Register agent' }))

    await screen.findByRole('heading', { name: /Copy this secret now/ })
    expect(screen.getByLabelText('Secret')).toHaveValue(SECRET)
    expect(screen.getByText('agent-medibot-x7k2')).toBeInTheDocument()
    const body = calls.find((call) => call.method === 'POST')!.body as Record<string, unknown>
    expect(body).toMatchObject({
      name: 'MediBot',
      ownerUserId: KASUN.id,
      allowedScopes: ['openid', 'doctors:read', 'payments:write'],
      riskyScopes: ['payments:write'],
      redirectUris: ['http://localhost:3000/callback'],
      allowedResources: ['https://mcp.medibot.local'],
    })
    expect(new Date(body.expiresAt as string).getTime()).toBe(new Date(2026, 11, 31, 23, 59, 59).getTime())
  })

  it('forgets the secret after "I have saved it" and stores it nowhere', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem')
    server()
    const { user } = await openForm()
    await user.type(screen.getByLabelText('Name'), 'MediBot')
    await user.click(screen.getByRole('button', { name: 'Register agent' }))
    await screen.findByRole('heading', { name: /Copy this secret now/ })

    await user.click(screen.getByRole('button', { name: 'I have saved it' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/agents'))
    expect(document.body.innerHTML).not.toContain(SECRET)
    expect(screen.getByTestId('location').dataset.state).not.toContain(SECRET)
    expect(JSON.stringify(setItem.mock.calls)).not.toContain(SECRET)
  })

  it('shows server errors next to the fields and focuses the first one', async () => {
    server(() =>
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Some fields are not valid',
        errors: {
          riskyScopes: 'Risky scopes must be among the allowed scopes',
          ownerUserId: 'Choose the owner’s account',
          'redirectUris[0]': 'Must use https (plain http only for localhost)',
          expiresAt: 'At most one year from now',
          'allowedResources[1]': 'Must use https (plain http only for localhost)',
        },
      }),
    )
    const { user } = await openForm()
    fireEvent.change(screen.getByLabelText('Redirect URIs'), { target: { value: '\nhttp://medibot.example.com/cb' } })
    fireEvent.change(screen.getByLabelText('API resources'), {
      target: { value: 'https://mcp.medibot.local\n\n\nhttp://api.example.com' },
    })

    await user.click(screen.getByRole('button', { name: 'Register agent' }))

    const owner = screen.getByLabelText('Owner (search by email)')
    await waitFor(() => expect(owner).toHaveFocus())
    expect(owner).toHaveAccessibleDescription(/owner/)
    expect(screen.getByLabelText('Redirect URIs')).toHaveAccessibleDescription(/Line 2: Must use https/)
    expect(screen.getByRole('group', { name: /Risky scopes/ })).toHaveAccessibleDescription(
      /Risky scopes must be among the allowed scopes/,
    )
    expect(screen.getByLabelText('Permission ends on')).toHaveAccessibleDescription(/At most one year from now/)
    expect(screen.getByLabelText('API resources')).toHaveAccessibleDescription(/Line 4: Must use https/)
  })

  it('never sends the form twice', async () => {
    let answer: (response: Response) => void = () => {}
    const calls = server(() => new Promise<Response>((resolve) => (answer = resolve)))
    const { user } = await openForm()
    await user.type(screen.getByLabelText('Name'), 'MediBot')

    await user.click(screen.getByRole('button', { name: 'Register agent' }))
    fireEvent.submit(screen.getByRole('button', { name: 'Registering…' }).closest('form')!)

    expect(calls.filter((call) => call.method === 'POST')).toHaveLength(1)
    answer(created())
    await screen.findByRole('heading', { name: /Copy this secret now/ })
  })
})
