import { screen } from '@testing-library/react'
import type { UserEvent } from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { Simulation } from '../api/policies.ts'
import { agent } from '../test/agents.ts'
import { fakeServer, giveCsrfCookie, jsonResponse, me, renderApp, type Call } from '../test/helpers.tsx'
import { POLICY_OPTIONS } from '../test/policies.ts'

const AT = '2027-01-04T04:30:00Z'
const ALLOWED: Simulation = { decision: 'allowed', reasonCode: 'allowed', at: AT, policy: null }

function server(answer: (call: Call) => Response, role: Parameters<typeof me>[0] = 'ADMIN') {
  giveCsrfCookie()
  return fakeServer((call) => {
    if (call.method === 'POST') {
      return answer(call)
    }
    return jsonResponse(200, call.path === '/admin/api/agents' ? [agent()] : POLICY_OPTIONS)
  }, me(role))
}

async function ask(user: UserEvent, action: string) {
  await user.selectOptions(await screen.findByLabelText('Agent'), agent().id)
  await user.selectOptions(screen.getByLabelText('Action'), action)
  await user.click(screen.getByRole('button', { name: 'Ask AgentPass' }))
}

describe('Playground page', () => {
  it('shows the decision, the rule behind it and the policy', async () => {
    const calls = server(() =>
      jsonResponse(200, {
        decision: 'denied',
        reasonCode: 'policy_time_window',
        at: AT,
        policy: { id: 'p1', name: 'Daytime only' },
      } satisfies Simulation),
    )
    const { user } = renderApp('/playground')
    await screen.findByLabelText('When')
    await user.type(screen.getByLabelText('When'), '2027-01-04T10:00')
    await ask(user, 'book_appointment')

    expect(await screen.findByText('Refused')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'MediBot: Book appointments' })).toBeInTheDocument()
    expect(screen.getByText('A policy does not allow it at this time.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Daytime only' })).toHaveAttribute('href', '/policies/p1')
    const posts = calls.filter((call) => call.method === 'POST')
    expect(posts.map((call) => [call.path, call.body])).toEqual([
      [
        '/admin/api/policies/simulate',
        { agentId: agent().id, action: 'book_appointment', at: new Date('2027-01-04T10:00').toISOString() },
      ],
    ])
  })

  it('asks about now when no time is chosen, and drops the old answer first', async () => {
    let answer: Response = jsonResponse(200, ALLOWED)
    const calls = server(() => answer)
    const { user } = renderApp('/playground')
    await ask(user, 'search_doctors')
    expect(await screen.findByText('Allowed')).toBeInTheDocument()
    expect(calls.at(-1)!.body).toEqual({ agentId: agent().id, action: 'search_doctors' })

    answer = jsonResponse(200, { ...ALLOWED, decision: 'approval_required', reasonCode: 'risky_scope' })
    await ask(user, 'pay')
    expect(await screen.findByText('A person must approve it first')).toBeInTheDocument()
    expect(screen.queryByText('Allowed')).not.toBeInTheDocument()
  })

  it('shows what is missing next to its field', async () => {
    const calls = server(() =>
      jsonResponse(400, {
        status: 400,
        code: 'validation_failed',
        detail: 'Please correct the highlighted fields',
        errors: { agentId: 'Choose an agent', action: 'Choose an action' },
      }),
    )
    const { user } = renderApp('/playground')
    await user.click(await screen.findByRole('button', { name: 'Ask AgentPass' }))

    expect(await screen.findByText('Choose an agent', { selector: 'li' })).toBeInTheDocument()
    expect(screen.getByLabelText('Agent')).toHaveFocus()
    expect(calls.at(-1)!.body).toMatchObject({ agentId: null })
  })

  it('shows an auditor the policy without a link to change it', async () => {
    server(() => jsonResponse(200, { ...ALLOWED, policy: { id: 'p1', name: 'Daytime only' } }), 'AUDITOR')
    const { user } = renderApp('/playground')
    await ask(user, 'pay')

    expect(await screen.findByText('Daytime only')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Daytime only' })).not.toBeInTheDocument()
  })
})
