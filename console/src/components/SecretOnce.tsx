import { useEffect, useRef, useState } from 'react'

interface SecretOnceProps {
  /** What the secret belongs to, for example "App" or "Agent". */
  label: string
  /** The public id that goes with the secret (client id). */
  id: string
  secret: string
  /** "I have saved it": the owner then drops the secret from its state. */
  onDone: () => void
}

type CopyState = 'idle' | 'copied' | 'manual'

/**
 * Shows a new secret once (apps now, agents later). The secret is only ever in the React state of the page that
 * received it: never in the URL, router state, browser storage or the console. Closing the tab asks first.
 */
export function SecretOnce({ label, id, secret, onDone }: SecretOnceProps) {
  const field = useRef<HTMLInputElement>(null)
  const [copy, setCopy] = useState<CopyState>('idle')

  useEffect(() => {
    const warn = (event: BeforeUnloadEvent) => event.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [])

  useEffect(() => {
    if (copy !== 'copied') {
      return undefined
    }
    const timer = window.setTimeout(() => setCopy('idle'), 2000)
    return () => window.clearTimeout(timer)
  }, [copy])

  async function copySecret() {
    try {
      if (!navigator.clipboard) {
        throw new Error('no clipboard')
      }
      await navigator.clipboard.writeText(secret)
      setCopy('copied')
    } catch {
      // Not allowed (permission, or not a secure page): let the admin copy it by hand.
      field.current?.focus()
      field.current?.select()
      setCopy('manual')
    }
  }

  return (
    <section className="secret-once" aria-labelledby="secret-once-title">
      <h2 id="secret-once-title">Copy this secret now — it will never be shown again.</h2>
      <p className="muted">
        AgentPass keeps only a fingerprint of it. If it is lost, make a new one with <strong>Rotate secret</strong>.
      </p>
      <dl className="facts">
        <dt>{label} id</dt>
        <dd>
          <code>{id}</code>
        </dd>
      </dl>
      <label className="field">
        <span>Secret</span>
        <input
          ref={field}
          className="secret-value"
          readOnly
          value={secret}
          autoComplete="off"
          spellCheck={false}
          data-1p-ignore
          data-lpignore="true"
          onFocus={(event) => event.currentTarget.select()}
        />
      </label>
      <output className="hint">
        {copy === 'copied' && 'Copied'}
        {copy === 'manual' && 'Press Ctrl+C to copy (Cmd+C on a Mac).'}
      </output>
      <div className="actions">
        <button type="button" className="button primary" onClick={() => void copySecret()}>
          Copy
        </button>
        <button type="button" className="button" onClick={onDone}>
          I have saved it
        </button>
      </div>
    </section>
  )
}
