import { useState } from 'react'
import { Link } from 'react-router'
import { messageOf } from '../api/client.ts'
import { endPolicy, listPolicies, type PolicyView } from '../api/policies.ts'
import { Alert, type AlertMessage } from '../components/Alert.tsx'
import { DataTable } from '../components/DataTable.tsx'
import { EmptyState } from '../components/EmptyState.tsx'
import { RulesIcon } from '../components/icons.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { PolicyStatus } from '../components/PolicyStatus.tsx'
import { useMay } from '../lib/me.ts'
import { POLICY_TYPES, policyAgents, policyText } from '../lib/policies.ts'
import { useConfirm } from '../lib/useConfirm.tsx'
import { useLoad } from '../lib/useLoad.ts'

/** Rules that make an agent's permission stricter (ADR 0007). A change counts for the agent's next action. */
export default function Policies() {
  const manage = useMay()('policies:manage')
  const { result: policies, error, retry } = useLoad(listPolicies)
  const [message, setMessage] = useState<AlertMessage | null>(null)
  const [busy, setBusy] = useState(false)
  const { ask, dialog } = useConfirm()

  async function end(policy: PolicyView) {
    const question = {
      title: `End “${policy.name}”?`,
      text: `It no longer stops anything, for: ${policyAgents(policy)}. It stays in the audit log. To use it again later, switch it off instead.`,
      yes: 'End policy',
      danger: true,
    }
    if (busy || !(await ask(question))) {
      return
    }
    setBusy(true)
    setMessage(null)
    try {
      await endPolicy(policy.id)
      setMessage({ tone: 'success', text: `“${policy.name}” has ended.` })
      retry()
    } catch (failure) {
      setMessage({ tone: 'error', text: messageOf(failure) })
    } finally {
      setBusy(false)
    }
  }

  const create = manage && (
    <Link className="button primary" to="/policies/new">
      New policy
    </Link>
  )

  return (
    <section>
      <PageHeader
        title="Policies"
        text="Rules that make agents stricter. A no always wins, and no rule can give an agent more."
        action={create}
      />
      {message && <Alert tone={message.tone}>{message.text}</Alert>}
      {error !== null ? (
        <Alert tone="error" onRetry={retry}>
          {error}
        </Alert>
      ) : (
        <DataTable
          label="Policies"
          rows={policies}
          rowKey={(policy) => policy.id}
          columns={[
            {
              title: 'Name',
              cell: (policy) => (
                <span>
                  {policy.name}
                  <span className="second-line">{POLICY_TYPES[policy.type].name}</span>
                </span>
              ),
            },
            { title: 'What it does', cell: (policy) => policyText(policy) },
            { title: 'For', cell: policyAgents },
            { title: 'Status', cell: (policy) => <PolicyStatus policy={policy} /> },
          ]}
          actions={
            manage
              ? (policy) => (
                  <>
                    <Link className="button" to={`/policies/${policy.id}`} aria-label={`Change ${policy.name}`}>
                      Change
                    </Link>
                    <button type="button" className="button danger" disabled={busy} aria-label={`End ${policy.name}`}
                      onClick={() => void end(policy)}>
                      End
                    </button>
                  </>
                )
              : undefined
          }
          empty={
            <EmptyState
              icon={<RulesIcon />}
              title="No policies yet."
              text="For example: a person approves every booking, or bookings only during the day."
            />
          }
        />
      )}
      {dialog}
    </section>
  )
}
