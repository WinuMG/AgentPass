import type { AgentPolicy } from '../api/policies.ts'
import { Badge } from './Badge.tsx'

export function PolicyStatus({ policy }: { policy: AgentPolicy }) {
  if (!policy.enabled) {
    return <Badge tone="paused">Off</Badge>
  }
  return policy.readable ? <Badge tone="ok">On</Badge> : <Badge tone="error">Cannot be read</Badge>
}
