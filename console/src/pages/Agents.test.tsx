import { screen, within } from '@testing-library/react'
import type { UserEvent } from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { agent } from '../test/agents.ts'
import { answerDialog, fakeServer, giveCsrfCookie, jsonResponse, me, renderApp } from '../test/helpers.tsx'

function rowOf(name: string): HTMLElement {
  return screen.getByRole('link', { name }).closest('tr')!
}

/** Chooses something from the menu at the end of the agent's row. */
async function choose(user: UserEvent, item: string) {
  await user.click(await screen.findByRole('button', { name: 'More for MediBot' }))
  await user.click(screen.getByRole('menuitem', { name: item }))
}

describe('Agents page', () => {
  it('lists agents with their owner, scopes, risky scopes marked in words, and status', async () => {
    fakeServer(() => jsonResponse(200, [agent(), agent({ id: '2', name: 'Helper', riskyScopes: [], status: 'expired' })]))
    renderApp('/agents')

    await screen.findByRole('link', { name: 'MediBot' })
    const row = rowOf('MediBot')
    expect(within(row).getByText('agent-medibot-x7k2')).toBeInTheDocument()
    expect(within(row).getByText('kasun@example.com')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'MediBot' })).toHaveAttribute(
      'href',
      '/agents/11111111-1111-1111-1111-111111111111',
    )
    expect(within(row).getByText('openid doctors:read')).toBeInTheDocument()
    const badge = within(row).getByText(/payments:write/, { selector: '.badge' })
    expect(badge).toHaveClass('risky')
    expect(badge).toHaveTextContent('risky')
    expect(within(row).getByText('Active')).toBeInTheDocument()
    expect(within(row).getByRole('button', { name: 'Suspend MediBot' })).toBeInTheDocument()

    const helper = rowOf('Helper')
    expect(within(helper).getByText('openid doctors:read payments:write')).toBeInTheDocument()
    expect(within(helper).getByText('Expired')).toBeInTheDocument()
    expect(within(helper).queryByRole('button', { name: /Suspend|Activate/ })).not.toBeInTheDocument()
  })

  it('opens from the overview with only the agents that end soon', async () => {
    const soon = new Date(Date.now() + 2 * 24 * 60 * 60 * 1000).toISOString()
    const later = new Date(Date.now() + 90 * 24 * 60 * 60 * 1000).toISOString()
    fakeServer(() => jsonResponse(200, [agent({ expiresAt: soon }), agent({ id: '2', name: 'Helper', expiresAt: later })]))
    const { user } = renderApp('/agents?show=ending')

    await screen.findByRole('link', { name: 'MediBot' })
    expect(screen.queryByRole('link', { name: 'Helper' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Show all agents' }))
    expect(screen.getByRole('link', { name: 'Helper' })).toBeInTheDocument()
  })

  it('offers no new secret for an agent that has ended', async () => {
    fakeServer(() => jsonResponse(200, [agent({ status: 'expired' })]))
    const { user } = renderApp('/agents')

    await user.click(await screen.findByRole('button', { name: 'More for MediBot' }))
    expect(screen.getAllByRole('menuitem').map((item) => item.textContent)).toEqual(['Delete'])
  })

  it('shows an auditor the agents without any button to change one', async () => {
    fakeServer(() => jsonResponse(200, [agent()]), me('AUDITOR'))
    renderApp('/agents')

    await screen.findByRole('link', { name: 'MediBot' })
    expect(within(rowOf('MediBot')).queryByRole('button')).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'New agent' })).not.toBeInTheDocument()
  })

  it('says when there are no agents', async () => {
    fakeServer(() => jsonResponse(200, []))
    renderApp('/agents')

    expect(await screen.findByText('No agents yet.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'New agent' })).toHaveAttribute('href', '/agents/new')
  })

  it('suspends with a reason and loads the list again', async () => {
    giveCsrfCookie()
    let suspended = false
    const calls = fakeServer((call) => {
      if (call.method === 'POST') {
        suspended = true
        return jsonResponse(204)
      }
      return jsonResponse(200, [agent({ status: suspended ? 'suspended' : 'active' })])
    })
    const { user } = renderApp('/agents')

    await user.click(await screen.findByRole('button', { name: 'Suspend MediBot' }))
    // Not without a reason: it goes into the audit log.
    await answerDialog(user, 'Suspend', 'stops at once')
    expect(await screen.findByRole('alert')).toHaveTextContent('Say why')
    expect(calls.every((call) => call.method === 'GET')).toBe(true)
    await user.type(screen.getByLabelText('Reason'), '  It books at night ')
    await answerDialog(user, 'Suspend')

    expect(await screen.findByRole('status')).toHaveTextContent('MediBot is suspended.')
    expect(await screen.findByRole('button', { name: 'Activate MediBot' })).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'POST')!.path).toBe(
      '/admin/api/agents/11111111-1111-1111-1111-111111111111/suspend',
    )
    expect(calls.find((call) => call.method === 'POST')!.body).toEqual({ reason: 'It books at night' })
  })

  it('does nothing when "Are you sure?" is cancelled', async () => {
    const calls = fakeServer(() => jsonResponse(200, [agent({ status: 'suspended' })]))
    const { user } = renderApp('/agents')

    await user.click(await screen.findByRole('button', { name: 'Activate MediBot' }))
    await answerDialog(user, 'Cancel', 'make a new secret first')

    expect(calls.every((call) => call.method === 'GET')).toBe(true)
  })

  it('shows a refusal such as an expired agent', async () => {
    giveCsrfCookie()
    fakeServer((call) =>
      call.method === 'POST'
        ? jsonResponse(409, { status: 409, code: 'agent_expired', detail: "This agent's permission has ended" })
        : jsonResponse(200, [agent({ status: 'suspended' })]),
    )
    const { user } = renderApp('/agents')

    await user.click(await screen.findByRole('button', { name: 'Activate MediBot' }))
    await answerDialog(user, 'Activate')

    expect(await screen.findByRole('alert')).toHaveTextContent("This agent's permission has ended")
  })

  it('gives an agent a new secret after "Are you sure?" and shows it once', async () => {
    giveCsrfCookie()
    const calls = fakeServer((call) =>
      call.method === 'POST'
        ? jsonResponse(200, { agent: agent(), clientSecret: 'new-agent-secret' })
        : jsonResponse(200, [agent()]),
    )
    const { user } = renderApp('/agents')

    await choose(user, 'Rotate secret of MediBot')
    await answerDialog(user, 'Make a new secret', 'The old secret stops working at once')

    expect(await screen.findByLabelText('Secret')).toHaveValue('new-agent-secret')
    expect(screen.getByText('agent-medibot-x7k2')).toBeInTheDocument()
    expect(calls.filter((call) => call.method === 'POST').map((call) => call.path)).toEqual([
      '/admin/api/agents/11111111-1111-1111-1111-111111111111/secret',
    ])

    await user.click(screen.getByRole('button', { name: 'I have saved it' }))

    expect(document.body.innerHTML).not.toContain('new-agent-secret')
    expect(screen.getByRole('status')).toHaveTextContent('the old one no longer works')
    expect(screen.getByRole('button', { name: 'More for MediBot' })).toBeInTheDocument()
  })

  it('keeps the old secret when "Are you sure?" is cancelled', async () => {
    const calls = fakeServer(() => jsonResponse(200, [agent()]))
    const { user } = renderApp('/agents')

    await choose(user, 'Rotate secret of MediBot')
    await answerDialog(user, 'Cancel')

    expect(calls.every((call) => call.method === 'GET')).toBe(true)
  })

  it('deletes only after the client id is typed', async () => {
    giveCsrfCookie()
    let deleted = false
    const calls = fakeServer((call) => {
      if (call.method === 'DELETE') {
        deleted = true
        return jsonResponse(204)
      }
      return jsonResponse(200, deleted ? [] : [agent()])
    })
    const { user } = renderApp('/agents')

    await choose(user, 'Delete MediBot')
    const dialog = screen.getByRole('dialog', { name: 'Delete MediBot?' })
    const button = within(dialog).getByRole('button', { name: 'Delete agent' })
    expect(button).toBeDisabled()
    await user.type(within(dialog).getByLabelText(/to confirm/), 'MediBot')
    expect(button).toBeDisabled()
    await user.clear(within(dialog).getByLabelText(/to confirm/))
    await user.type(within(dialog).getByLabelText(/to confirm/), 'agent-medibot-x7k2')
    await user.click(button)

    expect(await screen.findByText('No agents yet.')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'DELETE')!.path).toBe(
      '/admin/api/agents/11111111-1111-1111-1111-111111111111',
    )
  })
})
