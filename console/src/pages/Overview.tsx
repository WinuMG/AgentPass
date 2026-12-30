import { useState } from 'react'
import { Link } from 'react-router'
import { listAgents } from '../api/agents.ts'
import { countAudit } from '../api/audit.ts'
import { listClients } from '../api/clients.ts'
import { getSecuritySummary } from '../api/security.ts'
import { searchUsers } from '../api/users.ts'
import { EmptyState } from '../components/EmptyState.tsx'
import { AppIcon, BanIcon, BotIcon, ClockIcon, CrossCircleIcon, ShieldAlertIcon, UsersIcon } from '../components/icons.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { Tile } from '../components/Tile.tsx'
import { useMay } from '../lib/me.ts'
import { endsSoon } from '../lib/agents.ts'
import { toLocalMinute } from '../lib/localTime.ts'
import { useLoad, type Load } from '../lib/useLoad.ts'

const DAY_MS = 24 * 60 * 60 * 1000

/**
 * The console's first page: what needs a look, and what is set up. Every number loads on its own and opens the list
 * behind it, so one failing request never empties the page. Only what this person may see is asked for.
 */
export default function Overview() {
  const may = useMay()
  const agents = useLoad(listAgents)
  const working = part(agents, (all) => all.filter((agent) => agent.status === 'active').length)
  const ending = part(agents, (all) => all.filter((agent) => endsSoon(agent)).length)

  return (
    <section>
      <PageHeader title="Overview" text="What needs a look, and what is set up." />

      {agents.result?.length === 0 && may('agents:register') && (
        <EmptyState
          icon={<BotIcon />}
          title="Register your first agent"
          text="Give an AI agent its own identity, choose what it may do, and what it must ask about every time."
          action={
            <Link className="button primary" to="/agents/new">
              Register an agent
            </Link>
          }
        />
      )}

      <h2>Needs a look</h2>
      <ul className="tiles">
        {may('audit:read') && <LogTiles />}
        <Tile
          icon={<ClockIcon />}
          title="Ending soon"
          text="Agents that stop within 7 days"
          to="/agents?show=ending"
          load={ending}
          tone="warn"
        />
      </ul>

      <h2>Set up</h2>
      <ul className="tiles">
        {may('users:read') && <UsersTile />}
        <Tile icon={<BotIcon />} title="Agents" text="AI agents that can act now" to="/agents" load={working} />
        {may('apps:read') && <AppsTile />}
      </ul>
    </section>
  )
}

function LogTiles() {
  // One moment for the numbers and the links, so the list shows exactly what was counted.
  const [since] = useState(() => toLocalMinute(new Date(Date.now() - DAY_MS)))
  const from = new Date(since).toISOString()
  const blocked = useLoad((signal) => countAudit({ result: 'blocked', from }, signal))
  const denied = useLoad((signal) => countAudit({ result: 'denied', from }, signal))
  const refused = useLoad((signal) => getSecuritySummary(from, signal).then((all) => all.refusedCalls))
  const inLog = (result: string) => `/audit?${new URLSearchParams({ result, from: since }).toString()}`

  return (
    <>
      <Tile
        icon={<ShieldAlertIcon />}
        title="Refused tool calls"
        text="Agents that wanted more than they may, last 24 hours"
        to="/security"
        load={refused}
        tone="error"
      />
      <Tile
        icon={<BanIcon />}
        title="Blocked"
        text="Stopped by a tool or a limit, last 24 hours"
        to={inLog('blocked')}
        load={blocked}
        tone="error"
      />
      <Tile
        icon={<CrossCircleIcon />}
        title="Denied"
        text="Requests that got a no, last 24 hours"
        to={inLog('denied')}
        load={denied}
        tone="error"
      />
    </>
  )
}

function UsersTile() {
  const users = useLoad((signal) => searchUsers('', 0, signal).then((found) => found.total))
  return <Tile icon={<UsersIcon />} title="Users" text="People who can log in" to="/users" load={users} />
}

function AppsTile() {
  const apps = useLoad((signal) => listClients(signal).then((all) => all.filter((app) => !app.agent).length))
  return <Tile icon={<AppIcon />} title="Apps" text="Apps that people log in to" to="/apps" load={apps} />
}

/** A number taken from something that loads. */
function part<T>(load: Load<T>, pick: (result: T) => number): Load<number> {
  return { ...load, result: load.result === null ? null : pick(load.result) }
}
