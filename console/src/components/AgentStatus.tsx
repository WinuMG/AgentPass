import type { AgentStatus as Status } from '../api/agents.ts'
import { Badge, type BadgeTone } from './Badge.tsx'

const STATUS: Record<Status, { text: string; tone: BadgeTone }> = {
  active: { text: 'Active', tone: 'ok' },
  suspended: { text: 'Suspended', tone: 'paused' },
  revoked: { text: 'Revoked', tone: 'blocked' },
  expired: { text: 'Expired', tone: 'warn' },
}

export function AgentStatus({ status }: { status: Status }) {
  return <Badge tone={STATUS[status].tone}>{STATUS[status].text}</Badge>
}

/** What an agent may do; what a person must approve each time is marked, in words too. */
export function Permissions({ allowed, risky }: { allowed: string[]; risky: string[] }) {
  const free = allowed.filter((scope) => !risky.includes(scope))
  return (
    <span className="permissions">
      {free.length > 0 && <span>{free.join(' ')}</span>}
      {risky.map((scope) => (
        <span key={scope} className="badge risky">
          {scope} <span className="badge-note">risky</span>
        </span>
      ))}
    </span>
  )
}
