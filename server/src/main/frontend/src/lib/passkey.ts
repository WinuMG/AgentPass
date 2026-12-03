// Passkeys (WebAuthn) in the browser: add one to the account, sign in with one, or confirm it's you.
//
// The server sends the options as JSON with binary values in base64url; the browser needs ArrayBuffers. New
// browsers convert with PublicKeyCredential.parse*OptionsFromJSON and credential.toJSON(); older ones (Safari
// before 18.4, Firefox before 119) get the small fallback below. Raw browser error messages are never shown.
import type { LoginTarget } from '../api/auth.ts'
import { apiPost } from '../api/client.ts'
import type { PasskeyInfo } from '../api/passkeys.ts'

export class PasskeyError extends Error {
  /** The user closed the prompt or it timed out: nothing to report. */
  readonly cancelled: boolean

  constructor(message: string, cancelled = false) {
    super(message)
    this.name = 'PasskeyError'
    this.cancelled = cancelled
  }
}

type Json = Record<string, unknown>
type CredentialDescriptorJson = { id: string; type: string; transports?: string[] }

interface WebAuthnStatics {
  parseCreationOptionsFromJSON?: (options: Json) => PublicKeyCredentialCreationOptions
  parseRequestOptionsFromJSON?: (options: Json) => PublicKeyCredentialRequestOptions
  isConditionalMediationAvailable?: () => Promise<boolean>
}

function statics(): WebAuthnStatics {
  return window.PublicKeyCredential as unknown as WebAuthnStatics
}

export function isPasskeySupported(): boolean {
  return typeof window !== 'undefined' && typeof window.PublicKeyCredential === 'function'
}

/** True when the browser can offer passkeys in the email field's autofill. */
export async function isAutofillSupported(): Promise<boolean> {
  try {
    return isPasskeySupported() && (await statics().isConditionalMediationAvailable?.()) === true
  } catch {
    return false
  }
}

/** Adds a passkey to the logged-in account. The server may answer 403 reauth_required (an ApiError). */
export async function createPasskey(name?: string): Promise<PasskeyInfo> {
  const options = await apiPost<Json>('/api/auth/passkey/register/start')
  let credential: Credential | null
  try {
    credential = await navigator.credentials.create({ publicKey: creationOptions(options) })
  } catch (error) {
    throw friendly(error)
  }
  if (!(credential instanceof PublicKeyCredential)) {
    throw new PasskeyError('Cancelled or timed out', true)
  }
  return apiPost<PasskeyInfo>('/api/auth/passkey/register/finish', {
    credential: credentialJson(credential),
    name: name?.trim() || undefined,
  })
}

/**
 * Signs in with a passkey; returns where to go next, like a password login.
 *
 * @param conditional offer the passkey in the autofill instead of opening a prompt
 * @param signal      aborts a waiting request (only one passkey request can run at a time)
 */
export async function signInWithPasskey({
  conditional = false,
  signal,
  to,
}: { conditional?: boolean; signal?: AbortSignal; to?: LoginTarget } = {}): Promise<{ next: string }> {
  const options = await apiPost<Json>('/api/auth/passkey/login/start')
  if (signal?.aborted) {
    throw new PasskeyError('Cancelled or timed out', true)
  }
  let credential: Credential | null
  try {
    credential = await navigator.credentials.get({
      publicKey: requestOptions(options),
      ...(conditional ? { mediation: 'conditional' as CredentialMediationRequirement } : {}),
      signal,
    })
  } catch (error) {
    throw friendly(error)
  }
  if (!(credential instanceof PublicKeyCredential)) {
    throw new PasskeyError('Cancelled or timed out', true)
  }
  return apiPost<{ next: string }>('/api/auth/passkey/login/finish', {
    credential: credentialJson(credential),
    ...(to !== undefined && { to }),
  })
}

/**
 * "Confirm it's you" for a user who is already logged in, before a risky approval: only this account's passkeys
 * are offered, and who is logged in never changes. The server may answer 409 no_passkey (an ApiError).
 */
export async function confirmWithPasskey(): Promise<void> {
  const options = await apiPost<Json>('/api/auth/passkey/confirm/start')
  let credential: Credential | null
  try {
    credential = await navigator.credentials.get({ publicKey: requestOptions(options) })
  } catch (error) {
    throw friendly(error)
  }
  if (!(credential instanceof PublicKeyCredential)) {
    throw new PasskeyError('Cancelled or timed out', true)
  }
  await apiPost<void>('/api/auth/passkey/confirm/finish', { credential: credentialJson(credential) })
}

function friendly(error: unknown): PasskeyError {
  const name = error instanceof DOMException || error instanceof Error ? error.name : ''
  switch (name) {
    case 'NotAllowedError':
    case 'AbortError':
      return new PasskeyError('Cancelled or timed out', true)
    case 'InvalidStateError':
      return new PasskeyError('This device already has a passkey for your account')
    case 'SecurityError':
      return new PasskeyError('Passkeys need localhost or HTTPS')
    case 'NotSupportedError':
      return new PasskeyError('This device does not support passkeys')
    default:
      return new PasskeyError('The passkey request did not work. Please try again.')
  }
}

// JSON ⇄ browser objects

export function creationOptions(options: Json): PublicKeyCredentialCreationOptions {
  const parse = statics().parseCreationOptionsFromJSON
  if (parse) {
    return parse(options)
  }
  const user = options.user as Json
  return {
    ...(options as unknown as PublicKeyCredentialCreationOptions),
    challenge: fromBase64Url(options.challenge as string),
    user: { ...(user as unknown as PublicKeyCredentialUserEntity), id: fromBase64Url(user.id as string) },
    excludeCredentials: descriptors(options.excludeCredentials),
  }
}

export function requestOptions(options: Json): PublicKeyCredentialRequestOptions {
  const parse = statics().parseRequestOptionsFromJSON
  if (parse) {
    return parse(options)
  }
  return {
    ...(options as unknown as PublicKeyCredentialRequestOptions),
    challenge: fromBase64Url(options.challenge as string),
    allowCredentials: descriptors(options.allowCredentials),
  }
}

function descriptors(value: unknown): PublicKeyCredentialDescriptor[] | undefined {
  if (!Array.isArray(value)) {
    return undefined
  }
  return (value as CredentialDescriptorJson[]).map((descriptor) => ({
    ...(descriptor as unknown as PublicKeyCredentialDescriptor),
    id: fromBase64Url(descriptor.id),
  }))
}

/** The credential as JSON for the server: toJSON() when the browser has it, else the same shape by hand. */
export function credentialJson(credential: PublicKeyCredential): Json {
  // Typed as always present, but missing in older browsers.
  const toJson = (credential as unknown as { toJSON?: () => unknown }).toJSON
  if (typeof toJson === 'function') {
    return toJson.call(credential) as Json
  }
  const response = credential.response as AuthenticatorResponse & {
    attestationObject?: ArrayBuffer
    authenticatorData?: ArrayBuffer
    signature?: ArrayBuffer
    userHandle?: ArrayBuffer | null
    getTransports?: () => string[]
  }
  const json: Json = { clientDataJSON: toBase64Url(response.clientDataJSON) }
  if (response.attestationObject) {
    json.attestationObject = toBase64Url(response.attestationObject)
    json.transports = response.getTransports?.() ?? []
  }
  if (response.authenticatorData) {
    json.authenticatorData = toBase64Url(response.authenticatorData)
  }
  if (response.signature) {
    json.signature = toBase64Url(response.signature)
  }
  if (response.userHandle) {
    json.userHandle = toBase64Url(response.userHandle)
  }
  return {
    id: credential.id,
    rawId: toBase64Url(credential.rawId),
    type: credential.type,
    authenticatorAttachment: credential.authenticatorAttachment ?? undefined,
    response: json,
    clientExtensionResults: credential.getClientExtensionResults(),
  }
}

export function fromBase64Url(value: string): ArrayBuffer {
  const base64 = value.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(value.length / 4) * 4, '=')
  const binary = atob(base64)
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i)
  }
  return bytes.buffer
}

export function toBase64Url(value: ArrayBuffer): string {
  let binary = ''
  for (const byte of new Uint8Array(value)) {
    binary += String.fromCharCode(byte)
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}
