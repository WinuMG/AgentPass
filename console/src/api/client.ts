// The AgentPass Admin API (/admin/api/*), with the same rules as the user pages' client:
//
// - Same origin only: the HttpOnly session cookie is sent by the browser; JavaScript never sees it.
// - CSRF: every change sends the XSRF-TOKEN cookie back in the X-XSRF-TOKEN header. When the cookie is missing,
//   GET /api/auth/csrf creates it. A 403 without a problem "code" is Spring Security's CSRF refusal: one retry with
//   a fresh token. A 403 WITH a code (forbidden, strong_login_required) is a real answer and is not retried.
// - Errors: RFC 9457 problems with a stable "code". Server text is shown only for 4xx answers.

export interface Problem {
  status: number
  code?: string
  detail?: string
  errors?: Record<string, string>
}

export class ApiError extends Error {
  readonly problem: Problem

  constructor(problem: Problem) {
    super(problem.detail ?? `Request failed (${problem.status})`)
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

async function send(path: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch(path, {
      ...init,
      credentials: 'same-origin',
      headers: { Accept: 'application/json, application/problem+json', ...init.headers },
    })
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error
    }
    throw new ApiError({ status: 0, code: 'network_error', detail: 'Cannot reach AgentPass. Is the server running?' })
  }
}

async function refreshCsrfToken(): Promise<string> {
  await send('/api/auth/csrf', { method: 'GET' })
  const token = readCookie(CSRF_COOKIE)
  if (token === undefined) {
    throw new ApiError({ status: 0, code: 'csrf_unavailable', detail: 'Could not start a secure session. Reload.' })
  }
  return token
}

async function body(response: Response): Promise<unknown> {
  const isJson = response.headers.get('content-type')?.includes('json') ?? false
  return response.status === 204 || !isJson ? undefined : response.json()
}

async function parse<T>(response: Response): Promise<T> {
  const data = await body(response)
  if (!response.ok) {
    const problem = (data ?? {}) as Partial<Problem>
    // Never show raw server text for server errors.
    const detail =
      response.status >= 500
        ? 'Something went wrong on the server. Please try again.'
        : (problem.detail ?? `Request failed (${response.status})`)
    throw new ApiError({ ...problem, status: response.status, detail })
  }
  return data as T
}

async function hasProblemCode(response: Response): Promise<boolean> {
  try {
    const data = (await body(response.clone())) as Partial<Problem> | undefined
    return typeof data?.code === 'string'
  } catch {
    return false
  }
}

async function change<T>(method: 'POST' | 'PUT' | 'DELETE', path: string, payload?: unknown): Promise<T> {
  const attempt = async (token: string) =>
    send(path, {
      method,
      headers: { 'Content-Type': 'application/json', [CSRF_HEADER]: token },
      body: payload === undefined ? undefined : JSON.stringify(payload),
    })

  let response = await attempt(readCookie(CSRF_COOKIE) ?? (await refreshCsrfToken()))
  if (response.status === 403 && !(await hasProblemCode(response))) {
    response = await attempt(await refreshCsrfToken())
  }
  return parse<T>(response)
}

export async function adminGet<T>(path: string, signal?: AbortSignal): Promise<T> {
  return parse<T>(await send(`/admin/api${path}`, { method: 'GET', signal }))
}

export function adminPost<T = void>(path: string, payload?: unknown): Promise<T> {
  return change<T>('POST', `/admin/api${path}`, payload)
}

export function adminPut<T = void>(path: string, payload: unknown): Promise<T> {
  return change<T>('PUT', `/admin/api${path}`, payload)
}

export function adminDelete<T = void>(path: string): Promise<T> {
  return change<T>('DELETE', `/admin/api${path}`)
}

/** A change outside the Admin API; `path` is the whole path. */
export function post<T = void>(path: string): Promise<T> {
  return change<T>('POST', path)
}

/** A message that is always safe to show. */
export function messageOf(error: unknown): string {
  return error instanceof ApiError ? error.message : 'Something went wrong. Please try again.'
}
