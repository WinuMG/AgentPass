import { screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { goToServerPage } from '../navigation.ts'
import { COULD_NOT_SAVE } from './ConsentPage.tsx'
import { giveCsrfCookie, jsonResponse, mockFetch, renderApp } from '../test/helpers.tsx'

vi.mock('../navigation.ts', () => ({ goToServerPage: vi.fn() }))

const CONSENT = {
  kind: 'app',
  requestId: 'req-1',
  clientName: 'Test App',
  scopes: [
    { name: 'openid', description: 'Confirm who you are' },
    { name: 'email', description: 'See your email address' },
  ],
  dynamic: false,
  returnHost: null,
  resource: null,
  resourceName: null,
}

const AGENT_CONSENT = {
  kind: 'agent',
  requestId: 'req-2',
  agentName: 'MediBot',
  ownerEmail: 'owner@example.com',
  scopes: [
    { name: 'openid', description: 'Confirm who you are' },
    { name: 'doctors:read', description: 'See the list of doctors' },
  ],
  riskyScopes: [{ name: 'payments:write', description: 'Make payments for you' }],
  durations: ['1h', '1d', '7d'],
}

describe('ConsentPage', () => {
  beforeEach(() => {
    vi.mocked(goToServerPage).mockClear()
  })

  it('shows the app and the scopes in plain words', async () => {
    mockFetch(jsonResponse(200, CONSENT))

    renderApp('/consent')

    expect(await screen.findByRole('heading', { name: 'Allow Test App?' })).toBeInTheDocument()
    expect(screen.getByText('See your email address')).toBeInTheDocument()
    expect(screen.getByText('Confirm who you are')).toBeInTheDocument()
  })

  it('warns that a self-registered app proves nothing by its name, and shows where it sends you back', async () => {
    mockFetch(jsonResponse(200, { ...CONSENT, clientName: 'Google', dynamic: true, returnHost: '127.0.0.1:51234' }))

    renderApp('/consent')

    expect(await screen.findByRole('heading', { name: 'This app registered itself' })).toBeInTheDocument()
    expect(screen.getByRole('note')).toHaveTextContent('the name above proves nothing')
    expect(screen.getByText('127.0.0.1:51234')).toBeInTheDocument()
  })

  it('names the API the token will be for', async () => {
    mockFetch(jsonResponse(200, { ...CONSENT, resource: 'https://mcp.medibot.local', resourceName: 'MediBot tools' }))

    renderApp('/consent')

    expect(await screen.findByText('MediBot tools')).toBeInTheDocument()
    expect(screen.getByText('https://mcp.medibot.local')).toBeInTheDocument()
  })

  it('shows no warning for an app an admin added', async () => {
    mockFetch(jsonResponse(200, CONSENT))

    renderApp('/consent')

    await screen.findByRole('heading', { name: 'Allow Test App?' })
    expect(screen.queryByRole('note')).not.toBeInTheDocument()
  })

  it('sends Allow with the request id and goes back to the app', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, CONSENT),
      jsonResponse(200, { redirect: 'http://localhost:3000/callback?code=abc&state=xyz' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('button', { name: 'Allow' }))

    await waitFor(() =>
      expect(goToServerPage).toHaveBeenCalledWith('http://localhost:3000/callback?code=abc&state=xyz'),
    )
    expect(fetchMock.mock.calls[1]![0]).toBe('/api/consent')
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({ requestId: 'req-1', decision: 'allow' })
  })

  it('sends Deny', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, CONSENT),
      jsonResponse(200, { redirect: 'http://localhost:3000/callback?error=access_denied&state=xyz' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('button', { name: 'Deny' }))

    await waitFor(() =>
      expect(goToServerPage).toHaveBeenCalledWith('http://localhost:3000/callback?error=access_denied&state=xyz'),
    )
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({ requestId: 'req-1', decision: 'deny' })
  })

  it('shows the server message when the request has ended', async () => {
    mockFetch(
      jsonResponse(404, {
        status: 404,
        code: 'no_pending_request',
        detail: 'This sign-in request has ended. Go back to the app and start again.',
      }),
    )

    renderApp('/consent')

    expect(await screen.findByRole('alert')).toHaveTextContent('This sign-in request has ended')
    expect(screen.queryByRole('button', { name: 'Allow' })).not.toBeInTheDocument()
  })

  it('shows an error from the answer and lets the user try again', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, CONSENT),
      jsonResponse(409, { status: 409, code: 'consent_changed', detail: 'Another sign-in was started' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('button', { name: 'Allow' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Another sign-in was started')
    expect(screen.getByRole('button', { name: 'Allow' })).toBeEnabled()
    expect(goToServerPage).not.toHaveBeenCalled()
  })

  it('says the answer was not saved after a server error, and Allow can simply be clicked again', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, AGENT_CONSENT),
      jsonResponse(500, { status: 500, title: 'Internal Server Error' }),
      jsonResponse(200, { redirect: 'http://localhost:3000/callback?code=abc&state=xyz' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('radio', { name: '7 days' }))
    await user.click(screen.getByRole('button', { name: 'Allow' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(COULD_NOT_SAVE)
    expect(screen.getByRole('alert')).not.toHaveTextContent('Internal Server Error')
    expect(screen.getByRole('radio', { name: '7 days' })).toBeChecked()
    await user.click(screen.getByRole('button', { name: 'Allow' }))
    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith('http://localhost:3000/callback?code=abc&state=xyz'))
  })

  it('removes the buttons when Allow finds the sign-in request has ended', async () => {
    giveCsrfCookie()
    mockFetch(
      jsonResponse(200, AGENT_CONSENT),
      jsonResponse(404, {
        status: 404,
        code: 'no_pending_request',
        detail: 'This sign-in request has ended. Go back to the app and start again.',
      }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('button', { name: 'Allow' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('This sign-in request has ended')
    expect(screen.queryByRole('button', { name: 'Allow' })).not.toBeInTheDocument()
  })

  it('shows the agent version: agent, owner, scopes, risky actions and how long', async () => {
    mockFetch(jsonResponse(200, AGENT_CONSENT))

    renderApp('/consent')

    expect(await screen.findByRole('heading', { name: 'Allow MediBot to act for you?' })).toBeInTheDocument()
    expect(screen.getByText('owner@example.com')).toBeInTheDocument()
    expect(screen.getByText('See the list of doctors')).toBeInTheDocument()
    const risky = screen.getByRole('region', { name: /will ask you each time/ })
    expect(risky).toHaveTextContent('Make payments for you')
    const durations = screen.getByRole('group', { name: 'For how long?' })
    expect(durations).toBeInTheDocument()
    expect(screen.getByRole('radio', { name: '1 hour' })).toBeChecked()
    expect(screen.getByRole('radio', { name: '1 day' })).not.toBeChecked()
    expect(screen.getByRole('radio', { name: '7 days' })).not.toBeChecked()
  })

  it('sends the chosen duration with Allow', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, AGENT_CONSENT),
      jsonResponse(200, { redirect: 'http://localhost:3000/callback?code=abc&state=xyz' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('radio', { name: '1 day' }))
    await user.click(screen.getByRole('button', { name: 'Allow' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalledWith('http://localhost:3000/callback?code=abc&state=xyz'))
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({
      requestId: 'req-2',
      decision: 'allow',
      duration: '1d',
    })
  })

  it('sends Deny for an agent without a duration', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(200, AGENT_CONSENT),
      jsonResponse(200, { redirect: 'http://localhost:3000/callback?error=access_denied' }),
    )
    const { user } = renderApp('/consent')

    await user.click(await screen.findByRole('button', { name: 'Deny' }))

    await waitFor(() => expect(goToServerPage).toHaveBeenCalled())
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({ requestId: 'req-2', decision: 'deny' })
  })

  it('has no risky box when the agent has no risky actions, and the app version has no durations', async () => {
    mockFetch(jsonResponse(200, { ...AGENT_CONSENT, riskyScopes: [] }))
    renderApp('/consent')

    await screen.findByRole('heading', { name: 'Allow MediBot to act for you?' })
    expect(screen.queryByRole('region', { name: /will ask you each time/ })).not.toBeInTheDocument()
  })

  it('shows no duration choice for an app', async () => {
    mockFetch(jsonResponse(200, CONSENT))
    renderApp('/consent')

    await screen.findByRole('heading', { name: 'Allow Test App?' })
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
  })

  it('sends people who are not logged in to the login page', async () => {
    mockFetch(jsonResponse(401, { status: 401, code: 'not_logged_in', detail: 'Please log in' }))

    renderApp('/consent')

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/login'))
  })
})
