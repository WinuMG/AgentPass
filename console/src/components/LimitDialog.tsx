import { useId, useRef, useState, type FormEvent } from 'react'
import { changeAgentLimit, type AgentDetail } from '../api/agents.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from './Alert.tsx'
import { Dialog } from './Dialog.tsx'

const MAX = 10_000

interface LimitDialogProps {
  agent: AgentDetail
  onClose: () => void
  /** The limit is another one now: load the agent again. */
  onChanged: () => void
}

/** How many tool calls an agent may try in a minute. Counts for its next call. */
export function LimitDialog({ agent, onClose, onChanged }: LimitDialogProps) {
  const id = useId()
  const [enabled, setEnabled] = useState(agent.limit.enabled)
  const [perMinute, setPerMinute] = useState(String(agent.limit.perMinute))
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [outdated, setOutdated] = useState(false)
  const field = useRef<HTMLInputElement>(null)

  async function submit(event: FormEvent) {
    event.preventDefault()
    const calls = Number(perMinute)
    if (perMinute.trim() === '' || !Number.isInteger(calls) || calls < 1 || calls > MAX) {
      setError(`Give a whole number from 1 to ${MAX}.`)
      field.current?.focus()
      return
    }
    setBusy(true)
    setError(null)
    try {
      await changeAgentLimit(agent.id, { enabled, perMinute: calls, version: agent.limit.version })
      onClose()
      onChanged()
    } catch (failure) {
      setOutdated(failure instanceof ApiError && failure.code === 'limit_changed')
      setError(messageOf(failure))
      setBusy(false)
    }
  }

  return (
    <Dialog
      title={`Limit of ${agent.name}`}
      first={field}
      onClose={onClose}
      busy={busy}
      actions={
        <>
          {outdated ? (
            <button
              type="button"
              className="button primary"
              onClick={() => {
                onClose()
                onChanged()
              }}
            >
              Load the newest limit
            </button>
          ) : (
            <button type="submit" form={id} className="button primary" disabled={busy}>
              {busy ? 'Saving…' : 'Save limit'}
            </button>
          )}
          <button type="button" className="button" disabled={busy} onClick={onClose}>
            Cancel
          </button>
        </>
      }
    >
      <p>Over the limit the agent waits until the minute is over. An approval it holds stays good.</p>
      {error && <Alert tone="error">{error}</Alert>}
      <form id={id} onSubmit={(event) => void submit(event)} noValidate>
        <div className="field">
          <label htmlFor={`${id}-calls`}>Calls a minute</label>
          <input
            id={`${id}-calls`}
            ref={field}
            type="number"
            inputMode="numeric"
            min={1}
            max={MAX}
            step={1}
            value={perMinute}
            disabled={busy}
            aria-describedby={`${id}-hint`}
            onChange={(event) => setPerMinute(event.target.value)}
          />
          <p className="muted" id={`${id}-hint`}>
            For all users of the agent together. Refused calls count too.
          </p>
        </div>
        <label className="check switch">
          <input
            type="checkbox"
            role="switch"
            checked={enabled}
            aria-checked={enabled}
            disabled={busy}
            onChange={(event) => setEnabled(event.target.checked)}
          />
          <span>Limit switched on</span>
        </label>
      </form>
    </Dialog>
  )
}
