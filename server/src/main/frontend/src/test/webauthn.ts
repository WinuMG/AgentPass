// A fake WebAuthn browser API for tests: PublicKeyCredential (with its static helpers) and navigator.credentials.
import { afterEach, vi } from 'vitest'

type Json = Record<string, unknown>

interface Options {
  /** The browser has parseCreationOptionsFromJSON / parseRequestOptionsFromJSON (new browsers). */
  jsonHelpers?: boolean
  /** isConditionalMediationAvailable() answers true (passkeys in the autofill). */
  autofill?: boolean
}

export function installWebAuthn({ jsonHelpers = true, autofill = false }: Options = {}) {
  class FakePublicKeyCredential {
    readonly type = 'public-key'
    readonly authenticatorAttachment = 'platform'
    readonly json: Json

    constructor(json: Json) {
      this.json = json
    }

    get id() {
      return this.json.id as string
    }

    toJSON() {
      return this.json
    }

    getClientExtensionResults() {
      return {}
    }
  }

  const statics: Record<string, unknown> = {
    isConditionalMediationAvailable: vi.fn(async () => autofill),
  }
  if (jsonHelpers) {
    statics.parseCreationOptionsFromJSON = vi.fn((options: Json) => ({ ...options, parsedBy: 'browser' }))
    statics.parseRequestOptionsFromJSON = vi.fn((options: Json) => ({ ...options, parsedBy: 'browser' }))
  }
  Object.assign(FakePublicKeyCredential, statics)
  vi.stubGlobal('PublicKeyCredential', FakePublicKeyCredential)

  const credentials = { create: vi.fn(), get: vi.fn() }
  Object.defineProperty(navigator, 'credentials', { value: credentials, configurable: true })

  return {
    credentials,
    statics,
    credential: (json: Json) => new FakePublicKeyCredential(json),
  }
}

/** A DOMException as the browser throws it, for example NotAllowedError when the user cancels. */
export function domError(name: string): DOMException {
  return new DOMException('raw browser message', name)
}

afterEach(() => {
  Reflect.deleteProperty(navigator, 'credentials')
})
