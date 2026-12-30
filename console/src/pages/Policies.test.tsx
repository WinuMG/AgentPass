import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { agent } from '../test/agents.ts'
import { answerDialog, fakeServer, giveCsrfCookie, jsonResponse, me, renderApp, type Call } from '../test/helpers.tsx'
import { POLICY_OPTIONS, policy } from '../test/policies.ts'

const ID = '22222222-2222-2222-2222-222222222222'
const HELPER = '33333333-3333-3333-3333-333333333333'

/** Answers what the form asks for; `write` answers the save. */
function forForm(write: (call: Call) => Response, saved = policy()) {
  giveCsrfCookie()
  return fakeServer((call) => {
    if (call.method !== 'GET') {
      return write(call)
    }
    switch (call.path) {
      case '/admin/api/policies/options':
        return jsonResponse(200, POLICY_OPTIONS)
      case '/admin/api/agents':
        return jsonResponse(200, [agent(), agent({ id: HELPER, name: 'Helper', clientId: 'agent-helper-a2b3' })])
      case '/admin/api/policies':
        return jsonResponse(200, [])
      default:
        return jsonResponse(200, saved)
    }
  })
}

const sent = (calls: Call[]) => calls.filter((call) => call.method !== 'GET').at(-1)

describe('Policies page', () => {
  it('says in words what each policy does and for whom', async () => {
    fakeServer(() =>
      jsonResponse(200, [
        policy(),
        policy({ id: '2', name: 'No medicine', type: 'SCOPE_RESTRICTION', config: { scopes: ['medicine:order'] },
          appliesToAll: true, agents: [] }),
        policy({ id: '3', name: 'Nobody', agents: [], enabled: false }),
      ]),
    )
    renderApp('/policies')

    const table = await screen.findByRole('table', { name: 'Policies' })
    const [, first, second, third] = await waitFor(() => {
      const rows = within(table).getAllByRole('row')
      expect(rows).toHaveLength(4)
      return rows
    })
    expect(first).toHaveTextContent('Bookings need a yes')
    expect(first).toHaveTextContent('Book appointments: a person approves each one')
    expect(first).toHaveTextContent('MediBot')
    expect(second).toHaveTextContent('Never: medicine:order')
    expect(second).toHaveTextContent('Every agent')
    expect(third).toHaveTextContent('No agent')
    expect(third).toHaveTextContent('Off')
  })

  it('ends a policy after "Are you sure?" and loads the list again', async () => {
    giveCsrfCookie()
    let ended = false
    const calls = fakeServer((call) => {
      if (call.method === 'DELETE') {
        ended = true
        return jsonResponse(204)
      }
      return jsonResponse(200, ended ? [] : [policy()])
    })
    const { user } = renderApp('/policies')

    await user.click(await screen.findByRole('button', { name: 'End Bookings need a yes' }))
    await answerDialog(user, 'End policy', 'no longer stops anything, for: MediBot')

    expect(await screen.findByText('No policies yet.')).toBeInTheDocument()
    expect(sent(calls)!.path).toBe(`/admin/api/policies/${ID}`)
  })

  it('shows an auditor the policies without any button', async () => {
    fakeServer(() => jsonResponse(200, [policy()]), me('AUDITOR'))
    renderApp('/policies')

    await screen.findByText('Bookings need a yes')
    expect(screen.queryByRole('button', { name: /End/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Change|New policy/ })).not.toBeInTheDocument()
  })

  it('keeps an auditor out of the form', async () => {
    fakeServer(() => jsonResponse(200, []), me('AUDITOR'))
    renderApp('/policies/new')

    expect(await screen.findByRole('heading', { name: 'Your role does not include this page' })).toBeInTheDocument()
  })
})

describe('Policy form', () => {
  it('creates an approval rule for one agent, offering only actions a person can approve', async () => {
    const calls = forForm(() => jsonResponse(201, policy()))
    const { user } = renderApp('/policies/new')

    await user.type(await screen.findByLabelText('Name'), '  Bookings need a yes ')
    expect(screen.getByRole('checkbox', { name: /Book appointments/ })).toBeChecked()
    expect(screen.queryByRole('checkbox', { name: /Search doctors/ })).not.toBeInTheDocument()
    await user.click(screen.getByRole('checkbox', { name: /MediBot/ }))
    await user.click(screen.getByRole('button', { name: 'Save policy' }))

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/policies'))
    expect(sent(calls)).toMatchObject({
      method: 'POST',
      path: '/admin/api/policies',
      body: {
        name: 'Bookings need a yes',
        type: 'ACTION_APPROVAL',
        config: { actions: ['book_appointment'] },
        appliesToAll: false,
        agentIds: ['11111111-1111-1111-1111-111111111111'],
        enabled: true,
      },
    })
  })

  it('creates allowed hours for every agent, and says when they pass midnight', async () => {
    const calls = forForm(() => jsonResponse(201, policy()))
    const { user } = renderApp('/policies/new')

    await user.click(await screen.findByRole('radio', { name: /Allowed hours/ }))
    await user.type(screen.getByLabelText('Name'), 'Night')
    await user.clear(screen.getByLabelText('From'))
    await user.type(screen.getByLabelText('From'), '22:00')
    await user.clear(screen.getByLabelText('Until'))
    await user.type(screen.getByLabelText('Until'), '06:00')
    expect(screen.getByLabelText('Until')).toHaveAccessibleDescription(/the next day/)
    await user.clear(screen.getByLabelText('Time zone'))
    await user.type(screen.getByLabelText('Time zone'), 'Asia/Colombo')
    await user.click(screen.getByRole('radio', { name: /Every agent/ }))
    await user.click(screen.getByRole('button', { name: 'Save policy' }))

    await waitFor(() => expect(sent(calls)).toBeDefined())
    expect(sent(calls)!.body).toMatchObject({
      type: 'TIME_WINDOW',
      config: { actions: ['book_appointment'], start: '22:00', end: '06:00', timeZone: 'Asia/Colombo' },
      appliesToAll: true,
      agentIds: [],
    })
  })

  it('shows a refusal next to its field and moves the focus there', async () => {
    forForm(() =>
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Please correct the highlighted fields',
        errors: { scopes: 'Choose at least one permission' },
      }),
    )
    const { user } = renderApp('/policies/new')

    await user.click(await screen.findByRole('radio', { name: /Forbidden permissions/ }))
    await user.click(screen.getByRole('button', { name: 'Save policy' }))

    expect(await screen.findByText('Choose at least one permission')).toBeInTheDocument()
    expect(screen.getByRole('checkbox', { name: /doctors:read/ })).toHaveFocus()
  })

  it('changes a policy with the version it was based on, and keeps its kind', async () => {
    const calls = forForm(() => jsonResponse(200, policy()))
    const { user } = renderApp(`/policies/${ID}`)

    await user.click(await screen.findByRole('switch', { name: 'Switched on' }))
    expect(screen.queryByRole('radio', { name: /Allowed hours/ })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Save policy' }))

    await waitFor(() => expect(sent(calls)).toBeDefined())
    expect(sent(calls)).toMatchObject({
      method: 'PUT',
      path: `/admin/api/policies/${ID}`,
      body: { version: 3, enabled: false, agentIds: ['11111111-1111-1111-1111-111111111111'] },
    })
  })

  it('offers the newest version when somebody else saved first', async () => {
    let newest = policy()
    giveCsrfCookie()
    fakeServer((call) => {
      if (call.method === 'PUT') {
        newest = policy({ name: 'Their change', version: 4 })
        return jsonResponse(409, { status: 409, code: 'policy_changed', detail: 'Somebody else changed this policy' })
      }
      if (call.path.endsWith('/options')) {
        return jsonResponse(200, POLICY_OPTIONS)
      }
      return jsonResponse(200, call.path.endsWith('/agents') ? [agent()] : newest)
    })
    const { user } = renderApp(`/policies/${ID}`)

    await user.clear(await screen.findByLabelText('Name'))
    await user.type(screen.getByLabelText('Name'), 'My change')
    await user.click(screen.getByRole('button', { name: 'Save policy' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Somebody else changed this policy')
    expect(screen.getByLabelText('Name')).toHaveValue('My change')

    await user.click(screen.getByRole('button', { name: 'Load the newest version' }))
    await waitFor(() => expect(screen.getByLabelText('Name')).toHaveValue('Their change'))
  })

  it('does not guess settings that cannot be read', async () => {
    forForm(() => jsonResponse(200, policy()), policy({ readable: false, config: { actions: 5 } as never }))
    renderApp(`/policies/${ID}`)

    expect(await screen.findByText(/cannot be read/)).toBeInTheDocument()
    expect(screen.getByRole('checkbox', { name: /Book appointments/ })).not.toBeChecked()
  })
})
