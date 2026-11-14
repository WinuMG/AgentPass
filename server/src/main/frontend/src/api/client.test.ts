import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch } from '../test/helpers.tsx'
import { ApiError, apiDelete, apiGet, apiPost, messageOf } from './client.ts'

describe('apiPost', () => {
  it('sends JSON with the CSRF token from the cookie in the X-XSRF-TOKEN header', async () => {
    giveCsrfCookie('abc123')
    const fetchMock = mockFetch(jsonResponse(200, { ok: true }))

    await apiPost('/api/thing', { a: 1 })

    const [url, init] = fetchMock.mock.calls[0]!
    expect(url).toBe('/api/thing')
    expect(init?.method).toBe('POST')
    expect(init?.credentials).toBe('same-origin')
    expect(init?.body).toBe('{"a":1}')
    expect(init?.headers).toMatchObject({ 'Content-Type': 'application/json', 'X-XSRF-TOKEN': 'abc123' })
  })

  it('asks the server for a CSRF cookie first when there is none', async () => {
    const fetchMock = mockFetch()
    fetchMock.mockImplementationOnce(async () => {
      // GET /api/auth/csrf: the server sets the cookie
      giveCsrfCookie('fresh')
      return jsonResponse(204)
    })
    fetchMock.mockResolvedValueOnce(jsonResponse(204))

    await apiPost('/api/auth/logout')

    expect(fetchMock.mock.calls[0]![0]).toBe('/api/auth/csrf')
    expect(fetchMock.mock.calls[1]![1]?.headers).toMatchObject({ 'X-XSRF-TOKEN': 'fresh' })
  })

  it('retries once with a fresh token when the server refuses the old one', async () => {
    giveCsrfCookie('old')
    const fetchMock = mockFetch(jsonResponse(403))
    fetchMock.mockImplementationOnce(async () => {
      giveCsrfCookie('new')
      return jsonResponse(204)
    })
    fetchMock.mockResolvedValueOnce(jsonResponse(204))

    await apiPost('/api/auth/logout')

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(fetchMock.mock.calls[2]![1]?.headers).toMatchObject({ 'X-XSRF-TOKEN': 'new' })
  })

  it('does not retry a 403 that is a real answer of the API', async () => {
    giveCsrfCookie('abc')
    const fetchMock = mockFetch(
      jsonResponse(403, { status: 403, code: 'reauth_required', detail: 'Please log in again' }),
    )

    const error = await apiPost('/api/auth/passkey/register/start').catch((err: unknown) => err)

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect((error as ApiError).code).toBe('reauth_required')
  })
})

describe('apiDelete', () => {
  it('sends DELETE with the CSRF token', async () => {
    giveCsrfCookie('abc')
    const fetchMock = mockFetch(jsonResponse(204))

    await apiDelete('/api/account/passkeys/p1')

    expect(fetchMock.mock.calls[0]![1]?.method).toBe('DELETE')
    expect(fetchMock.mock.calls[0]![1]?.headers).toMatchObject({ 'X-XSRF-TOKEN': 'abc' })
  })
})

describe('errors', () => {
  it('turns a problem response into an ApiError with code and message', async () => {
    mockFetch(jsonResponse(401, { status: 401, code: 'invalid_credentials', detail: 'Email or password is wrong' }))

    const error = await apiGet('/api/account').catch((err: unknown) => err)

    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).status).toBe(401)
    expect((error as ApiError).code).toBe('invalid_credentials')
    expect(messageOf(error)).toBe('Email or password is wrong')
  })

  it('gives a friendly message when the server cannot be reached', async () => {
    const fetchMock = mockFetch()
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'))

    const error = await apiGet('/api/account').catch((err: unknown) => err)

    expect((error as ApiError).code).toBe('network_error')
    expect(messageOf(error)).toMatch(/Cannot reach AgentPass/)
  })

  it('never shows raw details of unexpected errors', () => {
    expect(messageOf(new Error('NullPointerException at line 42'))).toBe('Something went wrong. Please try again.')
  })
})
