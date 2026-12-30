import { useId, useRef, useState, type FormEvent } from 'react'
import { suspendAgent, type AgentView } from '../api/agents.ts'
import { messageOf } from '../api/client.ts'
import { Alert } from './Alert.tsx'
import { Dialog } from './Dialog.tsx'

const MAX_REASON = 200

interface SuspendDialogProps {
  agent: AgentView
  onClose: () => void
  onSuspended: () => void
}

/** The kill switch: stops an agent at once, and asks why. The reason is kept in the audit log. */
export function SuspendDialog({ agent, onClose, onSuspended }: SuspendDialogProps) {
  const id = useId()
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const field = useRef<HTMLInputElement>(null)

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (reason.trim() === '') {
      setError('Say why this agent is suspended.')
      field.current?.focus()
      return
    }
    setBusy(true)
    setError(null)
    try {
      await suspendAgent(agent.id, reason.trim())
      onSuspended()
    } catch (failure) {
      setError(messageOf(failure))
      setBusy(false)
    }
  }

  return (
    <Dialog
      title={`Suspend ${agent.name}?`}
      first={field}
      onClose={onClose}
      busy={busy}
      actions={
        <>
          <button type="submit" form={id} className="button danger-fill" disabled={busy}>
            {busy ? 'Suspending…' : 'Suspend'}
          </button>
          <button type="button" className="button" disabled={busy} onClick={onClose}>
            Cancel
          </button>
        </>
      }
    >
      <p>
        It stops at once. Every token it has and every approval that is waiting never works again, also after you
        activate it. Its users then log in to it again.
      </p>
      {error && <Alert tone="error">{error}</Alert>}
      <form id={id} className="field" onSubmit={(event) => void submit(event)}>
        <label htmlFor={`${id}-reason`}>Reason</label>
        <input
          id={`${id}-reason`}
          ref={field}
          value={reason}
          maxLength={MAX_REASON}
          autoComplete="off"
          disabled={busy}
          aria-describedby={`${id}-hint`}
          onChange={(event) => setReason(event.target.value)}
        />
        <p className="muted" id={`${id}-hint`}>
          Kept in the audit log for good. Do not write anyone's personal details.
        </p>
      </form>
    </Dialog>
  )
}
