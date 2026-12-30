// Policies in plain words.
import type { AgentPolicy, PolicyType, PolicyView } from '../api/policies.ts'

export const POLICY_TYPES: Record<PolicyType, { name: string; text: string }> = {
  ACTION_APPROVAL: { name: 'Ask a person', text: 'A person must approve each action on their phone.' },
  TIME_WINDOW: { name: 'Allowed hours', text: 'Some actions work only between two times of the day.' },
  SCOPE_RESTRICTION: { name: 'Forbidden permissions', text: 'The agent may not use these permissions at all.' },
}

const ACTIONS: Record<string, string> = {
  search_doctors: 'Search doctors',
  book_appointment: 'Book appointments',
  order_medicine: 'Order medicine',
  pay: 'Pay',
  get_patient_record: 'Read the medical record',
}

/** "Book appointments"; a tool the console does not know keeps its own name. */
export const actionText = (action: string) => ACTIONS[action] ?? action

const list = (names: string[]) => names.join(', ')

/** What the policy does, in one sentence. */
export function policyText(policy: AgentPolicy): string {
  if (!policy.readable) {
    return 'Its settings cannot be read, so it refuses everything. Change it to repair it.'
  }
  const { config } = policy
  if ('scopes' in config) {
    return `Never: ${list(config.scopes)}`
  }
  const actions = list(config.actions.map(actionText))
  if ('timeZone' in config) {
    const night = config.end < config.start ? ' the next day' : ''
    return `${actions}: only from ${config.start} to ${config.end}${night} (${config.timeZone})`
  }
  return `${actions}: a person approves each one`
}

/** Which agents a policy is for. */
export function policyAgents(policy: PolicyView): string {
  if (policy.appliesToAll) {
    return 'Every agent'
  }
  return policy.agents.length === 0 ? 'No agent' : list(policy.agents.map((agent) => agent.name))
}
