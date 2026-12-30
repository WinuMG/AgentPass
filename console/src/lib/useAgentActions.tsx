import { useState, type ReactNode } from 'react'
import { activateAgent, deleteAgent, rotateAgentSecret, type AgentSecret, type AgentView } from '../api/agents.ts'
import { messageOf } from '../api/client.ts'
import type { AlertMessage } from '../components/Alert.tsx'
import { ConfirmDeleteDialog } from '../components/ConfirmDeleteDialog.tsx'
import { MoreMenu } from '../components/MoreMenu.tsx'
import { SecretOnce } from '../components/SecretOnce.tsx'
import { SuspendDialog } from '../components/SuspendDialog.tsx'
import { useConfirm, type Question } from './useConfirm.tsx'

interface AgentActions {
  /** Suspend or Activate, and the menu with the rest. Only for a person who may manage agents. */
  buttons: (agent: AgentView) => ReactNode
  /** Put this somewhere in the page. */
  dialogs: ReactNode
  /** A new secret, shown once instead of everything else; null when there is none. */
  secret: ReactNode
  message: AlertMessage | null
}

/**
 * Suspend, activate, new secret and delete, the same on the list and on the page of one agent.
 *
 * @param onChanged the agent is another one now: load it again
 */
export function useAgentActions(onChanged: (agent: AgentView, change: 'changed' | 'deleted') => void): AgentActions {
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [deleting, setDeleting] = useState<AgentView | null>(null)
  const [suspending, setSuspending] = useState<AgentView | null>(null)
  const [busy, setBusy] = useState(false)
  // A new secret lives only here, in memory, until "I have saved it" (or leaving the page) drops it.
  const [rotated, setRotated] = useState<AgentSecret | null>(null)
  const { ask, dialog } = useConfirm()

  async function run(question: Question, action: () => Promise<void>) {
    if (busy || !(await ask(question))) {
      return
    }
    setBusy(true)
    setMessage(null)
    try {
      await action()
    } catch (error) {
      setMessage({ tone: 'error', text: messageOf(error) })
    } finally {
      setBusy(false)
    }
  }

  const activate = (agent: AgentView) =>
    run(
      {
        title: `Activate ${agent.name} again?`,
        text:
          'It can act for its users again. Tokens and approvals from before stay dead: users log in to it again. ' +
          'If somebody else may know its secret, make a new secret first.',
        yes: 'Activate',
      },
      async () => {
        await activateAgent(agent.id)
        setMessage({ tone: 'success', text: `${agent.name} is active again.` })
        onChanged(agent, 'changed')
      },
    )

  const rotate = (agent: AgentView) =>
    run(
      {
        title: `Make a new secret for ${agent.name}?`,
        text: 'The old secret stops working at once: the agent must get the new one before it can act again.',
        yes: 'Make a new secret',
        danger: true,
      },
      async () => setRotated(await rotateAgentSecret(agent.id)),
    )

  const usable = (agent: AgentView) => agent.status === 'active' || agent.status === 'suspended'

  const buttons = (agent: AgentView) => (
    <>
      {agent.status === 'active' && (
        <button type="button" className="button" disabled={busy} aria-label={`Suspend ${agent.name}`}
          onClick={() => setSuspending(agent)}>
          Suspend
        </button>
      )}
      {agent.status === 'suspended' && (
        <button type="button" className="button" disabled={busy} aria-label={`Activate ${agent.name}`}
          onClick={() => void activate(agent)}>
          Activate
        </button>
      )}
      <MoreMenu
        of={agent.name}
        disabled={busy}
        items={[
          ...(usable(agent)
            ? [{ label: 'Rotate secret', name: `Rotate secret of ${agent.name}`, onSelect: () => void rotate(agent) }]
            : []),
          { label: 'Delete', name: `Delete ${agent.name}`, danger: true, onSelect: () => setDeleting(agent) },
        ]}
      />
    </>
  )

  const secret = rotated && (
    <SecretOnce
      label="Agent client"
      id={rotated.agent.clientId}
      secret={rotated.clientSecret}
      onDone={() => {
        setRotated(null)
        setMessage({
          tone: 'success',
          text: `The new secret of ${rotated.agent.name} is active; the old one no longer works.`,
        })
      }}
    />
  )

  const dialogs = (
    <>
      {dialog}
      {suspending && (
        <SuspendDialog
          agent={suspending}
          onClose={() => setSuspending(null)}
          onSuspended={() => {
            setMessage({ tone: 'success', text: `${suspending.name} is suspended.` })
            setSuspending(null)
            onChanged(suspending, 'changed')
          }}
        />
      )}
      {deleting && (
        <ConfirmDeleteDialog
          title={`Delete ${deleting.name}?`}
          confirmText={deleting.clientId}
          buttonLabel="Delete agent"
          onConfirm={() => deleteAgent(deleting.id)}
          onClose={() => setDeleting(null)}
          onDeleted={(outcome) => {
            setDeleting(null)
            setMessage({
              tone: 'success',
              text: outcome === 'deleted' ? `${deleting.name} was deleted.` : `${deleting.name} was already deleted.`,
            })
            onChanged(deleting, 'deleted')
          }}
        >
          <p>
            The agent <code>{deleting.clientId}</code> stops at once, and every permission users gave it is deleted.
            This cannot be undone.
          </p>
        </ConfirmDeleteDialog>
      )}
    </>
  )

  return { buttons, dialogs, secret, message }
}
