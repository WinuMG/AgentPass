import { describe, expect, it } from 'vitest'
import { giveCsrfCookie, jsonResponse, mockFetch } from '../test/helpers.tsx'
import { domError, installWebAuthn } from '../test/webauthn.ts'
import {
  PasskeyError,
  createPasskey,
  creationOptions,
  credentialJson,
  fromBase64Url,
  requestOptions,
  signInWithPasskey,
  toBase64Url,
} from './passkey.ts'

const CREATION = {
  challenge: 'AQID',
  rp: { id: 'localhost', name: 'AgentPass' },
  user: { id: 'BAUG', name: 'kasun@example.com', displayName: 'kasun@example.com' },
  excludeCredentials: [{ id: 'BwgJ', type: 'public-key', transports: ['internal'] }],
}

const PASSKEY = { id: 'p1', name: 'Laptop', createdAt: '2026-11-23T10:00:00Z', lastUsedAt: null, backedUp: true }

function bytes(buffer: BufferSource | undefined): number[] {
  return Array.from(new Uint8Array(buffer as ArrayBuffer))
}

describe('createPasskey', () => {
  it('lets the browser parse the options and sends toJSON() to finish', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.create.mockResolvedValue(webauthn.credential({ id: 'new-credential' }))
    const fetchMock = mockFetch(jsonResponse(200, CREATION), jsonResponse(201, PASSKEY))

    const added = await createPasskey('  Laptop  ')

    expect(added).toEqual(PASSKEY)
    expect(webauthn.statics.parseCreationOptionsFromJSON).toHaveBeenCalledWith(CREATION)
    expect(webauthn.credentials.create).toHaveBeenCalledWith({ publicKey: { ...CREATION, parsedBy: 'browser' } })
    expect(fetchMock.mock.calls[1]![0]).toBe('/api/auth/passkey/register/finish')
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({
      credential: { id: 'new-credential' },
      name: 'Laptop',
    })
  })

  it('turns a cancelled prompt into a quiet PasskeyError', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.create.mockRejectedValue(domError('NotAllowedError'))
    const fetchMock = mockFetch(jsonResponse(200, CREATION))

    const error = await createPasskey().catch((err: unknown) => err)

    expect(error).toBeInstanceOf(PasskeyError)
    expect((error as PasskeyError).cancelled).toBe(true)
    expect((error as PasskeyError).message).toBe('Cancelled or timed out')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('never shows the raw browser message', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.create.mockRejectedValue(domError('InvalidStateError'))
    mockFetch(jsonResponse(200, CREATION))

    const error = (await createPasskey().catch((err: unknown) => err)) as PasskeyError

    expect(error.message).toBe('This device already has a passkey for your account')
    expect(error.cancelled).toBe(false)
    expect(error.message).not.toContain('raw browser message')
  })
})

describe('signInWithPasskey', () => {
  it('asks for the autofill when conditional and sends the answer to finish', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    webauthn.credentials.get.mockResolvedValue(webauthn.credential({ id: 'cred' }))
    const fetchMock = mockFetch(
      jsonResponse(200, { challenge: 'AQID', rpId: 'localhost' }),
      jsonResponse(200, { next: '/account' }),
    )
    const controller = new AbortController()

    const result = await signInWithPasskey({ conditional: true, signal: controller.signal })

    expect(result).toEqual({ next: '/account' })
    expect(webauthn.credentials.get).toHaveBeenCalledWith(
      expect.objectContaining({ mediation: 'conditional', signal: controller.signal }),
    )
    expect(JSON.parse(fetchMock.mock.calls[1]![1]!.body as string)).toEqual({ credential: { id: 'cred' } })
  })

  it('does not open a prompt when already aborted', async () => {
    giveCsrfCookie()
    const webauthn = installWebAuthn()
    mockFetch(jsonResponse(200, { challenge: 'AQID' }))
    const controller = new AbortController()
    controller.abort()

    await expect(signInWithPasskey({ signal: controller.signal })).rejects.toMatchObject({ cancelled: true })
    expect(webauthn.credentials.get).not.toHaveBeenCalled()
  })
})

describe('older browsers without the JSON helpers', () => {
  it('converts the creation options by hand', () => {
    installWebAuthn({ jsonHelpers: false })

    const options = creationOptions(CREATION)

    expect(bytes(options.challenge)).toEqual([1, 2, 3])
    expect(bytes(options.user.id)).toEqual([4, 5, 6])
    expect(bytes(options.excludeCredentials![0]!.id)).toEqual([7, 8, 9])
    expect(options.excludeCredentials![0]!.transports).toEqual(['internal'])
    expect(options.rp).toEqual(CREATION.rp)
  })

  it('converts the request options by hand', () => {
    installWebAuthn({ jsonHelpers: false })

    const options = requestOptions({ challenge: 'AQID', allowCredentials: [{ id: 'BwgJ', type: 'public-key' }] })

    expect(bytes(options.challenge)).toEqual([1, 2, 3])
    expect(bytes(options.allowCredentials![0]!.id)).toEqual([7, 8, 9])
  })

  it('serialises a credential without toJSON()', () => {
    const buffer = (values: number[]) => new Uint8Array(values).buffer
    const credential = {
      id: 'BwgJ',
      rawId: buffer([7, 8, 9]),
      type: 'public-key',
      authenticatorAttachment: 'platform',
      response: {
        clientDataJSON: buffer([1]),
        authenticatorData: buffer([2]),
        signature: buffer([3]),
        userHandle: buffer([4, 5, 6]),
      },
      getClientExtensionResults: () => ({}),
    } as unknown as PublicKeyCredential

    expect(credentialJson(credential)).toEqual({
      id: 'BwgJ',
      rawId: 'BwgJ',
      type: 'public-key',
      authenticatorAttachment: 'platform',
      response: { clientDataJSON: 'AQ', authenticatorData: 'Ag', signature: 'Aw', userHandle: 'BAUG' },
      clientExtensionResults: {},
    })
  })

  it('base64url round-trips every byte value', () => {
    const all = new Uint8Array(256).map((_, i) => i)

    const encoded = toBase64Url(all.buffer)

    expect(encoded).not.toMatch(/[+/=]/)
    expect(bytes(fromBase64Url(encoded))).toEqual(Array.from(all))
  })
})
