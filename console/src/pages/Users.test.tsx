import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { Page, UserView } from '../api/users.ts'
import { account, answerDialog, giveCsrfCookie, goBack, jsonResponse, me, renderApp } from '../test/helpers.tsx'

const ME = account()
const KASUN = account({
  id: '00000000-0000-0000-0000-000000000002',
  email: 'kasun@example.com',
  roles: [],
  totpEnabled: true,
})
const NIMAL = account({
  id: '00000000-0000-0000-0000-000000000003',
  email: 'nimal@example.com',
  roles: [],
  totpEnabled: false,
  disabled: true,
  emailVerified: false,
  passkeyCount: 0,
})

function page(items: UserView[], total = items.length, number = 0): Page<UserView> {
  return { items, page: number, size: 20, total }
}

/** A fake server: /me is always the admin; other answers come from the handler. */
function fakeServer(
  handler: (url: URL, init: RequestInit | undefined) => Response | Promise<Response>,
  who = me(),
) {
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const url = new URL(String(input), 'http://console.test')
    if (url.pathname === '/admin/api/me') {
      return jsonResponse(200, who)
    }
    return handler(url, init)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function userCalls(fetchMock: ReturnType<typeof fakeServer>) {
  return fetchMock.mock.calls
    .map(([input, init]) => ({ url: new URL(String(input), 'http://console.test'), init }))
    .filter(({ url }) => url.pathname.startsWith('/admin/api/users'))
}

function rowOf(email: string): HTMLElement {
  return screen.getByRole('rowheader', { name: email }).closest('tr')!
}

describe('Users page', () => {
  it('lists accounts and leaves out actions on your own row', async () => {
    fakeServer(() => jsonResponse(200, page([ME, KASUN, NIMAL])))
    renderApp('/users')

    await screen.findByRole('rowheader', { name: KASUN.email })
    const kasun = rowOf(KASUN.email)
    expect(within(kasun).getByRole('button', { name: `Disable ${KASUN.email}` })).toBeInTheDocument()
    expect(within(kasun).getByRole('button', { name: `Reset 2-step for ${KASUN.email}` })).toBeInTheDocument()

    const nimal = rowOf(NIMAL.email)
    expect(within(nimal).getByText('Disabled')).toBeInTheDocument()
    expect(within(nimal).getByRole('button', { name: `Enable ${NIMAL.email}` })).toBeInTheDocument()
    expect(within(nimal).queryByRole('button', { name: /Reset 2-step/ })).not.toBeInTheDocument()

    const mine = rowOf(ME.email)
    expect(within(mine).queryByRole('button')).not.toBeInTheDocument()
    expect(within(mine).getByText('You')).toBeInTheDocument()
    expect(screen.getByText('3 accounts')).toBeInTheDocument()
  })

  it('disables an account after "Are you sure?" and loads the list again', async () => {
    giveCsrfCookie()
    let disabled = false
    const fetchMock = fakeServer((url, init) => {
      if (init?.method === 'POST' && url.pathname === `/admin/api/users/${KASUN.id}/disable`) {
        disabled = true
        return jsonResponse(204)
      }
      return jsonResponse(200, page([{ ...KASUN, disabled }]))
    })
    const { user } = renderApp('/users')

    await user.click(await screen.findByRole('button', { name: `Disable ${KASUN.email}` }))
    await answerDialog(user, 'Disable', KASUN.email)

    expect(await screen.findByRole('status')).toHaveTextContent(`${KASUN.email} is disabled.`)
    expect(await screen.findByRole('button', { name: `Enable ${KASUN.email}` })).toBeInTheDocument()
    const post = userCalls(fetchMock).find(({ init }) => init?.method === 'POST')!
    expect((post.init!.headers as Record<string, string>)['X-XSRF-TOKEN']).toBe('csrf-token-1')
  })

  it('does nothing when "Are you sure?" is cancelled', async () => {
    const fetchMock = fakeServer(() => jsonResponse(200, page([KASUN])))
    const { user } = renderApp('/users')

    await user.click(await screen.findByRole('button', { name: `Reset 2-step for ${KASUN.email}` }))
    await answerDialog(user, 'Cancel')

    expect(userCalls(fetchMock).every(({ init }) => init?.method === 'GET')).toBe(true)
  })

  it('deletes an account only after its email is typed, and loads the list again', async () => {
    giveCsrfCookie()
    let gone = false
    const fetchMock = fakeServer((url, init) => {
      if (init?.method === 'DELETE' && url.pathname === `/admin/api/users/${KASUN.id}`) {
        gone = true
        return jsonResponse(204)
      }
      return jsonResponse(200, page(gone ? [NIMAL] : [KASUN, NIMAL]))
    })
    const { user } = renderApp('/users')

    await user.click(await screen.findByRole('button', { name: `Delete ${KASUN.email}` }))
    const dialog = screen.getByRole('dialog', { name: `Delete ${KASUN.email}?` })
    const confirm = within(dialog).getByRole('button', { name: 'Delete account' })
    expect(confirm).toBeDisabled()
    await user.type(within(dialog).getByRole('textbox'), NIMAL.email)
    expect(confirm).toBeDisabled()
    await user.clear(within(dialog).getByRole('textbox'))
    await user.type(within(dialog).getByRole('textbox'), KASUN.email)
    await user.click(confirm)

    expect(await screen.findByRole('status')).toHaveTextContent(`${KASUN.email} was deleted.`)
    await waitFor(() => expect(screen.queryByRole('rowheader', { name: KASUN.email })).not.toBeInTheDocument())
    expect(userCalls(fetchMock).filter(({ init }) => init?.method === 'DELETE')).toHaveLength(1)
  })

  it('keeps the delete dialog open and says why when the server refuses', async () => {
    giveCsrfCookie()
    fakeServer((_url, init) =>
      init?.method === 'DELETE'
        ? jsonResponse(409, { status: 409, code: 'last_admin', detail: 'This is the last active admin' })
        : jsonResponse(200, page([KASUN])),
    )
    const { user } = renderApp('/users')

    await user.click(await screen.findByRole('button', { name: `Delete ${KASUN.email}` }))
    const dialog = screen.getByRole('dialog')
    await user.type(within(dialog).getByRole('textbox'), KASUN.email)
    await user.click(within(dialog).getByRole('button', { name: 'Delete account' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This is the last active admin')
  })

  it('shows a refusal from the server in the alert', async () => {
    giveCsrfCookie()
    fakeServer((_url, init) =>
      init?.method === 'DELETE'
        ? jsonResponse(404, { status: 404, code: 'not_found', detail: 'No such account' })
        : jsonResponse(200, page([KASUN])),
    )
    const { user } = renderApp('/users')

    await user.click(await screen.findByRole('button', { name: `Reset 2-step for ${KASUN.email}` }))
    await answerDialog(user, 'Turn off 2-step')

    expect(await screen.findByRole('alert')).toHaveTextContent('No such account')
  })

  it('searches after a pause, keeps ?search in the URL and cancels the older request', async () => {
    const signals: AbortSignal[] = []
    const fetchMock = fakeServer((url, init) => {
      signals.push(init!.signal!)
      // The first (unfiltered) answer never comes; the search must not wait for it.
      return url.searchParams.get('search') ? jsonResponse(200, page([KASUN])) : new Promise<Response>(() => {})
    })
    const { user } = renderApp('/users')
    await waitFor(() => expect(signals).toHaveLength(1))

    await user.type(screen.getByLabelText('Search by email'), 'kasun')

    expect(await screen.findByRole('rowheader', { name: KASUN.email })).toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent('/users?search=kasun')
    expect(signals[0]!.aborted).toBe(true)
    // One request for the whole word, not one per letter.
    const searches = userCalls(fetchMock).filter(({ url }) => url.searchParams.get('search'))
    expect(searches.map(({ url }) => url.searchParams.get('search'))).toEqual(['kasun'])
  })

  it('starts from ?search in the URL and pages through results', async () => {
    const fetchMock = fakeServer((url) => {
      const number = Number(url.searchParams.get('page'))
      return jsonResponse(200, page([number === 0 ? KASUN : NIMAL], 45, number))
    })
    const { user } = renderApp('/users?search=example')

    expect(await screen.findByRole('rowheader', { name: KASUN.email })).toBeInTheDocument()
    expect(screen.getByLabelText('Search by email')).toHaveValue('example')
    expect(screen.getByText('Page 1 of 3')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled()

    await user.click(screen.getByRole('button', { name: 'Next' }))

    expect(await screen.findByRole('rowheader', { name: NIMAL.email })).toBeInTheDocument()
    expect(screen.getByTestId('location')).toHaveTextContent('/users?search=example&page=1')
    const last = userCalls(fetchMock).at(-1)!.url
    expect(last.searchParams.get('search')).toBe('example')
    expect(last.searchParams.get('page')).toBe('1')
    expect(last.searchParams.get('size')).toBe('20')
  })

  it('Back brings back the search before, in the field as well', async () => {
    fakeServer((url) =>
      jsonResponse(200, page([KASUN], url.searchParams.get('search') === 'example' ? 25 : 1)),
    )
    const { user } = renderApp('/users?search=example')
    await user.click(await screen.findByRole('button', { name: 'Next' }))
    const field = screen.getByLabelText('Search by email')
    await user.clear(field)
    await user.type(field, 'kasun')
    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/users?search=kasun'))

    await goBack()

    await waitFor(() => expect(field).toHaveValue('example'))
    await new Promise((resolve) => setTimeout(resolve, 400))
    expect(screen.getByTestId('location')).toHaveTextContent('/users?search=example')
  })

  it('changes the roles of an account, and says when the server refuses', async () => {
    giveCsrfCookie()
    let refuse = true
    const fetchMock = fakeServer((_url, init) => {
      if (init?.method !== 'PUT') {
        return jsonResponse(200, page([{ ...KASUN, roles: ['DEVELOPER'] }]))
      }
      return refuse
        ? jsonResponse(409, { status: 409, code: 'last_admin', detail: 'This is the last active admin' })
        : jsonResponse(204)
    })
    const { user } = renderApp('/users')

    expect(await screen.findByText('Developer', { selector: '.badge' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: `Change the roles of ${KASUN.email}` }))
    const dialog = screen.getByRole('dialog', { name: `Roles of ${KASUN.email}` })
    expect(within(dialog).getByRole('checkbox', { name: /^Developer/ })).toBeChecked()
    await user.click(within(dialog).getByRole('checkbox', { name: /^Auditor/ }))
    await user.click(within(dialog).getByRole('checkbox', { name: /^Developer/ }))
    await user.click(within(dialog).getByRole('button', { name: 'Save roles' }))
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This is the last active admin')

    refuse = false
    await user.click(within(dialog).getByRole('button', { name: 'Save roles' }))

    expect(await screen.findByRole('status')).toHaveTextContent(`The roles of ${KASUN.email} are changed`)
    const sent = userCalls(fetchMock).filter(({ init }) => init?.method === 'PUT').at(-1)!
    expect(sent.url.pathname).toBe(`/admin/api/users/${KASUN.id}/roles`)
    expect(JSON.parse(sent.init!.body as string)).toEqual({ roles: ['AUDITOR'] })
  })

  it('shows what each role may do, as the server says it', async () => {
    fakeServer((url) =>
      url.pathname === '/admin/api/roles'
        ? jsonResponse(200, [
            { role: 'ADMIN', permissions: me().permissions },
            { role: 'AUDITOR', permissions: me('AUDITOR').permissions },
          ])
        : jsonResponse(200, page([KASUN])),
    )
    const { user } = renderApp('/users')

    await user.click(await screen.findByText('What each role may do'))

    const table = await screen.findByRole('region', { name: 'What each role may do' })
    const row = within(table).getByRole('rowheader', { name: 'Give and take roles' }).closest('tr')!
    expect(within(row).getAllByRole('cell').map((cell) => cell.textContent)).toEqual(['Yes', 'No'])
  })

  it('shows an auditor the accounts without any button to change one', async () => {
    fakeServer(() => jsonResponse(200, page([KASUN])), me('AUDITOR'))
    renderApp('/users')

    await screen.findByRole('rowheader', { name: KASUN.email })
    expect(within(rowOf(KASUN.email)).queryByRole('button')).not.toBeInTheDocument()
  })

  it('says when nothing matches', async () => {
    fakeServer(() => jsonResponse(200, page([])))
    renderApp('/users?search=nobody')

    expect(await screen.findByText('No account matches this search.')).toBeInTheDocument()
  })
})
