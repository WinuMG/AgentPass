import type { AgentView } from '../api/agents.ts'

const SOON_DAYS = 7

/** It still works, but only for a week or less: its permission ends soon. */
export function endsSoon(agent: AgentView, now: number = Date.now()): boolean {
  return agent.status === 'active' && new Date(agent.expiresAt).getTime() - now <= SOON_DAYS * 24 * 60 * 60 * 1000
}
