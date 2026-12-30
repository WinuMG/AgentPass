import { render, screen, within } from '@testing-library/react'
import userEvent, { type UserEvent } from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { expect, vi } from 'vitest'
import App from '../App.tsx'

/** A JSON answer like the server sends. Problems use application/problem+json. */
export function jsonResponse(status: number, body?: unknown): Response {
  if (body === undefined) {
    return new Response(null, { status })
  }
  const type = status >= 400 ? 'application/problem+json' : 'application/json'
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': type } })
}

/** A fake fetch that answers each request with the next response, and records the calls. */
export function mockFetch(...responses: Response[]) {
  const fetchMock = vi.fn<typeof fetch>()
  for (const response of responses) {
    fetchMock.mockResolvedValueOnce(response)
  }
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

/** Pretends the server already gave the browser a CSRF cookie. */
export function giveCsrfCookie(token = 'csrf-token-1') {
  document.cookie = `XSRF-TOKEN=${token}; path=/`
}

/** Shows where the router is now, so tests can check navigation. */
function LocationProbe() {
  const location = useLocation()
  return <div data-testid="location">{location.pathname + location.search}</div>
}

/** Renders the real app at a URL. */
export function renderApp(url: string) {
  const user = userEvent.setup()
  const view = render(
    <MemoryRouter initialEntries={[url]}>
      <App />
      <Routes>
        <Route path="*" element={<LocationProbe />} />
      </Routes>
    </MemoryRouter>,
  )
  return { user, ...view }
}

/** Answers the open "Are you sure?" with one of its buttons, after checking what it says. */
export async function answerDialog(user: UserEvent, button: string, text?: string): Promise<void> {
  const dialog = await screen.findByRole('dialog')
  if (text !== undefined) {
    expect(dialog).toHaveTextContent(text)
  }
  await user.click(within(dialog).getByRole('button', { name: button }))
}
