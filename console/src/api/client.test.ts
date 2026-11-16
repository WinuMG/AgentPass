import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch } from '../test/helpers.tsx'
import { adminDelete, adminGet, adminPost, adminPut, ApiError } from './client.ts'

function headersOf(init: RequestInit | undefined): Record<string, string> {
  return (init?.headers ?? {}) as Record<string, string>
}

describe('admin API client', () => {
  it('sends the CSRF cookie back in a header on changes', async () => {
    giveCsrfCookie('token-a')
    const fetchMock = mockFetch(jsonResponse(204))

    await adminPost('/users/1/disable')

    const [path, init] = fetchMock.mock.calls[0]!
    expect(path).toBe('/admin/api/users/1/disable')
    expect(init?.method).toBe('POST')
    expect(init?.credentials).toBe('same-origin')
    expect(headersOf(init)['X-XSRF-TOKEN']).toBe('token-a')
  })

  it('gets a CSRF cookie first when there is none', async () => {
    const fetchMock = mockFetch()
    fetchMock.mockImplementationOnce(async () => {
      giveCsrfCookie('fresh')
      return jsonResponse(204)
    })
    fetchMock.mockResolvedValueOnce(jsonResponse(200, { id: 'app' }))

    await adminPut('/clients/app', { name: 'App' })

    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/csrf')
    expect(headersOf(fetchMock.mock.calls[1]![1])['X-XSRF-TOKEN']).toBe('fresh')
    expect(fetchMock.mock.calls[1]![1]?.body).toBe(JSON.stringify({ name: 'App' }))
  })

  it('retries once with a new token after a CSRF refusal (403 without a code)', async () => {
    giveCsrfCookie('old')
    const fetchMock = mockFetch(jsonResponse(403, { status: 403, detail: 'Forbidden' }))
    fetchMock.mockImplementationOnce(async () => {
      giveCsrfCookie('new')
      return jsonResponse(204)
    })
    fetchMock.mockResolvedValueOnce(jsonResponse(204))

    await adminDelete('/users/1/totp')

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(fetchMock.mock.calls[1]![0]).toBe('/api/auth/csrf')
    expect(headersOf(fetchMock.mock.calls[2]![1])['X-XSRF-TOKEN']).toBe('new')
  })

  it('does not retry a real refusal (403 with a code)', async () => {
    giveCsrfCookie()
    const fetchMock = mockFetch(
      jsonResponse(403, { status: 403, code: 'strong_login_required', detail: 'Log in with a passkey.' }),
    )

    const error = await adminPost('/users/1/disable').catch((e: unknown) => e)

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('strong_login_required')
    expect((error as ApiError).status).toBe(403)
  })

  it('never shows the server text of a 5xx answer', async () => {
    mockFetch(jsonResponse(500, { status: 500, detail: 'org.postgresql.util.PSQLException: secret details' }))

    const error = (await adminGet('/users').catch((e: unknown) => e)) as ApiError

    expect(error.status).toBe(500)
    expect(error.message).not.toContain('PSQL')
  })

  it('turns a network failure into a clear message', async () => {
    const fetchMock = mockFetch()
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'))

    const error = (await adminGet('/users').catch((e: unknown) => e)) as ApiError

    expect(error.code).toBe('network_error')
  })

  it('passes the abort signal on to fetch', async () => {
    const fetchMock = mockFetch(jsonResponse(200, { items: [] }))
    const controller = new AbortController()

    await adminGet('/users', controller.signal)

    expect(fetchMock.mock.calls[0]![1]?.signal).toBe(controller.signal)
  })
})
