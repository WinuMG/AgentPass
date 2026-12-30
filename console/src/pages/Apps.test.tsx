import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { app } from '../test/apps.ts'
import { fakeServer, giveCsrfCookie, jsonResponse, renderApp } from '../test/helpers.tsx'

const PUBLIC_APP = app({
  id: 'spa',
  name: 'Browser app',
  type: 'public',
  redirectUris: ['https://spa.example.com/cb'],
  grantTypes: ['authorization_code'],
})

function rowOf(name: string): HTMLElement {
  return screen.getByRole('rowheader', { name }).closest('tr')!
}

describe('Apps page', () => {
  it('lists apps, with redirect URIs as plain text and never as links', async () => {
    fakeServer(() => jsonResponse(200, [app(), PUBLIC_APP]))
    renderApp('/apps')

    await screen.findByRole('rowheader', { name: 'Demo app' })
    const row = rowOf('Demo app')
    expect(within(row).getByText('demo-app')).toBeInTheDocument()
    expect(within(row).getByText('confidential')).toBeInTheDocument()
    expect(within(row).getByText('http://localhost:3000/callback')).toBeInTheDocument()
    expect(within(row).getByText('openid email')).toBeInTheDocument()
    expect(within(row).getByText('authorization_code, refresh_token')).toBeInTheDocument()
    expect(within(row).getAllByRole('link').map((link) => link.textContent)).toEqual(['Edit'])
    expect(screen.getByRole('main').querySelectorAll('a[href^="http"]')).toHaveLength(0)
    expect(within(rowOf('Browser app')).getByText('public')).toBeInTheDocument()
  })

  it('marks self-registered apps and filters by where an app came from, in the URL', async () => {
    const dynamicApp = app({ id: 'dyn-abcdefghijklmnopqrst', name: 'Desktop MCP client', type: 'public',
      dynamic: true, registeredIp: '203.0.113.9' })
    fakeServer(() => jsonResponse(200, [app(), dynamicApp]))
    const { user } = renderApp('/apps')

    await screen.findByRole('rowheader', { name: 'Desktop MCP client' })
    const badge = within(rowOf('Desktop MCP client')).getByText('Self-registered')
    expect(badge).toHaveAttribute('title', 'Registered from 203.0.113.9')
    expect(within(rowOf('Demo app')).queryByText('Self-registered')).not.toBeInTheDocument()
    expect(screen.getByText('1 app registered itself')).toBeInTheDocument()

    await user.click(screen.getByRole('radio', { name: 'Self-registered' }))
    expect(screen.getByTestId('location')).toHaveTextContent('/apps?source=dynamic')
    expect(screen.queryByRole('rowheader', { name: 'Demo app' })).not.toBeInTheDocument()
    expect(screen.getByRole('rowheader', { name: 'Desktop MCP client' })).toBeInTheDocument()

    await user.click(screen.getByRole('radio', { name: 'Added by an admin' }))
    expect(screen.getByRole('rowheader', { name: 'Demo app' })).toBeInTheDocument()
    expect(screen.queryByRole('rowheader', { name: 'Desktop MCP client' })).not.toBeInTheDocument()

    await user.click(screen.getByRole('radio', { name: 'All' }))
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/apps$/)
  })

  it("shows an AI agent's client without Edit or Delete", async () => {
    fakeServer(() => jsonResponse(200, [app({ id: 'agent-medibot-x7k2', name: 'MediBot', agent: true })]))
    renderApp('/apps')

    await screen.findByRole('rowheader', { name: 'MediBot' })
    const row = rowOf('MediBot')
    expect(within(row).getByText('AI agent')).toBeInTheDocument()
    expect(within(row).queryByRole('button', { name: /Delete/ })).not.toBeInTheDocument()
    expect(within(row).queryByRole('link', { name: /Edit/ })).not.toBeInTheDocument()
    expect(within(row).getByRole('link', { name: 'Agents page' })).toHaveAttribute('href', '/agents')
  })

  it('says when there are no apps yet', async () => {
    fakeServer(() => jsonResponse(200, []))
    renderApp('/apps')

    expect(await screen.findByText('No apps yet.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'New app' })).toHaveAttribute('href', '/apps/new')
  })

  it('shows when the list cannot load', async () => {
    fakeServer(() => jsonResponse(500, { status: 500, detail: 'java.lang.NullPointerException at Foo' }))
    renderApp('/apps')

    expect(await screen.findByRole('alert')).toHaveTextContent('Something went wrong on the server')
    expect(screen.queryByText(/NullPointer/)).not.toBeInTheDocument()
  })

  it('unlocks Delete only after the client id is typed; Cancel sends nothing', async () => {
    const calls = fakeServer(() => jsonResponse(200, [app()]))
    const { user } = renderApp('/apps')

    await user.click(await screen.findByRole('button', { name: 'Delete Demo app' }))
    const dialog = screen.getByRole('dialog', { name: 'Delete Demo app?' })
    const confirm = within(dialog).getByRole('button', { name: 'Delete app' })
    expect(dialog).toHaveTextContent('users must log in again')
    expect(confirm).toBeDisabled()
    await user.type(within(dialog).getByLabelText(/to confirm/), 'demo-ap')
    expect(confirm).toBeDisabled()

    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }))

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(calls.filter((call) => call.method === 'DELETE')).toHaveLength(0)
  })

  it('deletes after the id is typed and loads the list again', async () => {
    giveCsrfCookie()
    let deleted = false
    const calls = fakeServer((call) => {
      if (call.method === 'DELETE') {
        deleted = true
        return jsonResponse(204)
      }
      return jsonResponse(200, deleted ? [] : [app()])
    })
    const { user } = renderApp('/apps')

    await user.click(await screen.findByRole('button', { name: 'Delete Demo app' }))
    const dialog = screen.getByRole('dialog')
    await user.type(within(dialog).getByLabelText(/to confirm/), 'demo-app')
    await user.click(within(dialog).getByRole('button', { name: 'Delete app' }))

    expect(await screen.findByRole('status')).toHaveTextContent('Demo app (demo-app) was deleted.')
    expect(await screen.findByText('No apps yet.')).toBeInTheDocument()
    const remove = calls.find((call) => call.method === 'DELETE')!
    expect(remove.path).toBe('/admin/api/clients/demo-app')
    expect((remove.init!.headers as Record<string, string>)['X-XSRF-TOKEN']).toBe('csrf-token-1')
  })

  it('treats a 404 on delete as already deleted and refreshes the list', async () => {
    giveCsrfCookie()
    let lists = 0
    fakeServer((call) => {
      if (call.method === 'DELETE') {
        return jsonResponse(404, { status: 404, code: 'not_found', detail: 'No such app' })
      }
      lists += 1
      return jsonResponse(200, lists === 1 ? [app()] : [])
    })
    const { user } = renderApp('/apps')

    await user.click(await screen.findByRole('button', { name: 'Delete Demo app' }))
    await user.type(screen.getByLabelText(/to confirm/), 'demo-app')
    await user.click(screen.getByRole('button', { name: 'Delete app' }))

    expect(await screen.findByRole('status')).toHaveTextContent('was already deleted')
    await waitFor(() => expect(lists).toBe(2))
  })

  it('keeps the dialog open and shows a refusal', async () => {
    giveCsrfCookie()
    fakeServer((call) =>
      call.method === 'DELETE'
        ? jsonResponse(409, { status: 409, code: 'client_in_use', detail: 'This app is still in use' })
        : jsonResponse(200, [app()]),
    )
    const { user } = renderApp('/apps')

    await user.click(await screen.findByRole('button', { name: 'Delete Demo app' }))
    await user.type(screen.getByLabelText(/to confirm/), 'demo-app')
    await user.click(screen.getByRole('button', { name: 'Delete app' }))

    const dialog = screen.getByRole('dialog')
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This app is still in use')
  })
})
