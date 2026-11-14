// Small fetch wrapper for the AgentPass JSON API.
//
// - Same-origin only: the session cookie (HttpOnly) is sent automatically; JavaScript never sees it.
// - CSRF: Spring Security puts a token in the readable XSRF-TOKEN cookie; every POST sends it back in the
//   X-XSRF-TOKEN header. Another website can neither read our cookie nor set that header.
// - Errors: the server answers in RFC 9457 "problem" format with a stable `code` and a user-facing `detail`.

/** An API error, as sent by the server (RFC 9457 problem details). */
export interface Problem {
  status: number
  /** Stable machine-readable code, e.g. "invalid_credentials". */
  code?: string
  title?: string
  /** Message that can be shown to the user. */
  detail?: string
  /** Validation errors: field name to message. */
  errors?: Record<string, string>
}

export class ApiError extends Error {
  readonly problem: Problem

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title ?? `Request failed (${problem.status})`)
    this.name = 'ApiError'
    this.problem = problem
  }

  get status(): number {
    return this.problem.status
  }

  get code(): string | undefined {
    return this.problem.code
  }
}

const CSRF_COOKIE = 'XSRF-TOKEN'
const CSRF_HEADER = 'X-XSRF-TOKEN'

function readCookie(name: string): string | undefined {
  const prefix = `${name}=`
  const cookie = document.cookie.split('; ').find((part) => part.startsWith(prefix))
  return cookie === undefined ? undefined : decodeURIComponent(cookie.slice(prefix.length))
}

/** Asks the server for a CSRF cookie (it creates one lazily). */
async function refreshCsrfToken(): Promise<string> {
  await send('/api/auth/csrf', { method: 'GET' })
  const token = readCookie(CSRF_COOKIE)
  if (token === undefined) {
    throw new ApiError({
      status: 0,
      code: 'csrf_unavailable',
      detail: 'Could not start a secure session. Please reload the page.',
    })
  }
  return token
}

async function csrfToken(): Promise<string> {
  return readCookie(CSRF_COOKIE) ?? refreshCsrfToken()
}

async function send(path: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch(path, {
      ...init,
      credentials: 'same-origin',
      headers: { Accept: 'application/json, application/problem+json', ...init.headers },
    })
  } catch {
    throw new ApiError({
      status: 0,
      code: 'network_error',
      detail: 'Cannot reach AgentPass. Check your connection and try again.',
    })
  }
}

function fallbackMessage(status: number): string {
  if (status >= 500) {
    return 'Something went wrong on our side. Please try again in a moment.'
  }
  return `The request failed (${status}). Please try again.`
}

async function parse<T>(response: Response): Promise<T> {
  const isJson = response.headers.get('content-type')?.includes('json') ?? false
  const body: unknown = response.status === 204 || !isJson ? undefined : await response.json()
  if (!response.ok) {
    const problem = (body ?? {}) as Partial<Problem>
    throw new ApiError({
      ...problem,
      status: response.status,
      detail: problem.detail ?? fallbackMessage(response.status),
    })
  }
  return body as T
}

export async function apiGet<T>(path: string): Promise<T> {
  return parse<T>(await send(path, { method: 'GET' }))
}

/** A state-changing request: carries the CSRF token. */
async function apiChange<T>(method: 'POST' | 'DELETE', path: string, body?: unknown): Promise<T> {
  const attempt = async (token: string) =>
    send(path, {
      method,
      headers: { 'Content-Type': 'application/json', [CSRF_HEADER]: token },
      body: body === undefined ? undefined : JSON.stringify(body),
    })

  let response = await attempt(await csrfToken())
  if (response.status === 403 && !(await isApiProblem(response))) {
    // The CSRF token was replaced meanwhile (for example by a login or logout in another tab): fetch a fresh one
    // and try exactly once more. A 403 from our own API (it has a "code", such as reauth_required) is a real answer.
    response = await attempt(await refreshCsrfToken())
  }
  return parse<T>(response)
}

/** True for an RFC 9457 answer with a stable code; Spring Security's CSRF refusal has none. */
async function isApiProblem(response: Response): Promise<boolean> {
  if (!(response.headers.get('content-type')?.includes('json') ?? false)) {
    return false
  }
  try {
    const body = (await response.clone().json()) as Partial<Problem>
    return typeof body.code === 'string'
  } catch {
    return false
  }
}

export async function apiPost<T>(path: string, body?: unknown): Promise<T> {
  return apiChange<T>('POST', path, body)
}

export async function apiDelete<T = void>(path: string): Promise<T> {
  return apiChange<T>('DELETE', path)
}

/** A message that is always safe to show, whatever was thrown. */
export function messageOf(error: unknown): string {
  return error instanceof ApiError ? error.message : 'Something went wrong. Please try again.'
}
