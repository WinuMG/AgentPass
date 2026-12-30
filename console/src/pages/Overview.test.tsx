import { screen } from '@testing-library/react'
import { expect, it } from 'vitest'
import { agent } from '../test/agents.ts'
import { app } from '../test/apps.ts'
import { fakeServer, jsonResponse, me, renderApp, type Call } from '../test/helpers.tsx'

const DAY_MS = 24 * 60 * 60 * 1000
const inDays = (days: number) => new Date(Date.now() + days * DAY_MS).toISOString()

const AGENTS = [
  agent({ id: '1', expiresAt: inDays(3) }),
  agent({ id: '2', expiresAt: inDays(60) }),
  agent({ id: '3', expiresAt: inDays(3), status: 'suspended' }),
]

function answer(call: Call): Response {
  const page = (total: number) => jsonResponse(200, { items: [], page: 0, size: 1, total })
  switch (call.path) {
    case '/admin/api/agents':
      return jsonResponse(200, AGENTS)
    case '/admin/api/clients':
      return jsonResponse(200, [app(), app({ id: 'agent-medibot', agent: true })])
    case '/admin/api/users':
      return page(1204)
    case '/admin/api/security/summary':
      return jsonResponse(200, { from: '', to: '', refusedCalls: 7, limitsReached: 0, suspensions: 0, agents: [] })
    default:
      return page(call.url.searchParams.get('result') === 'blocked' ? 3 : 0)
  }
}

const tile = (name: RegExp) => screen.findByRole('link', { name })

it('shows each number, and leads to the list behind it', async () => {
  const calls = fakeServer(answer)
  renderApp('/')

  const blocked = await tile(/^Blocked\s*3/)
  expect(await tile(/^Denied\s*0/)).toBeInTheDocument()
  expect(await tile(/^Refused tool calls\s*7/)).toHaveAttribute('href', '/security')
  expect(await tile(/^Ending soon\s*1/)).toHaveAttribute('href', '/agents?show=ending')
  expect(await tile(/^Users\s*1,204/)).toHaveAttribute('href', '/users')
  // Suspended agents cannot act, and an agent's own client is not an app.
  expect(await tile(/^Agents\s*2/)).toHaveAttribute('href', '/agents')
  expect(await tile(/^Apps\s*1/)).toHaveAttribute('href', '/apps')

  // The list opens with exactly the time that was counted.
  const link = new URL(blocked.getAttribute('href')!, 'http://console.test')
  const asked = calls.find((call) => call.url.searchParams.get('result') === 'blocked')!
  expect(link.pathname).toBe('/audit')
  expect(link.searchParams.get('result')).toBe('blocked')
  expect(new Date(link.searchParams.get('from')!).toISOString()).toBe(asked.url.searchParams.get('from'))
})

it('keeps the other numbers when one cannot be loaded, and tries only that one again', async () => {
  let broken = true
  const calls = fakeServer((call) =>
    call.path === '/admin/api/users' && broken
      ? jsonResponse(500, { status: 500, detail: 'Users are not available' })
      : answer(call),
  )
  const { user } = renderApp('/')

  const again = await screen.findByRole('button', { name: 'Try again: Users' })
  expect(await tile(/^Agents\s*2/)).toBeInTheDocument()
  broken = false
  calls.length = 0
  await user.click(again)

  expect(await tile(/^Users\s*1,204/)).toBeInTheDocument()
  expect(calls.map((call) => call.path)).toEqual(['/admin/api/users'])
})

it('says what to do first when there is no agent yet', async () => {
  fakeServer((call) => (call.path === '/admin/api/agents' ? jsonResponse(200, []) : answer(call)))
  renderApp('/')

  expect(await screen.findByRole('link', { name: 'Register an agent' })).toHaveAttribute('href', '/agents/new')
})

it('asks only for what a developer may see', async () => {
  const calls = fakeServer(answer, me('DEVELOPER'))
  renderApp('/')

  expect(await tile(/^Agents\s*2/)).toBeInTheDocument()
  expect(screen.queryByRole('link', { name: /^(Refused|Blocked|Denied|Users\s*1|Apps)/ })).not.toBeInTheDocument()
  expect(calls.map((call) => call.path)).toEqual(['/admin/api/agents'])
})
