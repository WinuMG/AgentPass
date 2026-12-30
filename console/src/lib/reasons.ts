// Why AgentPass, or a tool, said no or asked for an approval, in plain words.
const REASONS: Record<string, string> = {
  allowed: 'No rule is against it',
  risky_scope: 'A person approves each use of this permission',
  policy_scope_restriction: 'A policy forbids this permission',
  policy_time_window: 'A policy does not allow it at this time',
  policy_action_approval: 'A policy asks for a person’s approval',
  policy_unreadable: 'A policy cannot be read, so nothing is allowed',
  insufficient_scope: 'The agent does not have this permission',
  unknown_action: 'AgentPass does not know this action',
  wrong_audience: 'The token was for another API',
  token_inactive: 'The agent cannot act: suspended, ended, or its owner is disabled',
  agent_not_active: 'The agent is not active',
  account_not_active: 'The account is not active',
  old_agent_token: 'A token from before the agent was suspended',
  token_revoked: 'The token was cancelled',
  consent_ended: 'The person no longer allows this agent',
  app_deleted: 'The app was deleted',
  approval_used: 'The approval was used already',
  approval_mismatch: 'The approval was for something else',
  approval_without_details: 'The approval does not say what it is for',
  not_own_record: 'Somebody else’s medical record',
  not_own_order: 'Somebody else’s order',
  payee_mismatch: 'Another receiver than the order says',
  no_person: 'No person behind this call',
}

/** A reason the console does not know shows its own name. */
export const reasonText = (reason: string) => REASONS[reason] ?? reason
