import { useState } from 'react'
import { Link } from 'react-router'
import { eventText, type AuditRow } from '../api/audit.ts'
import {
  getSecurityEvents,
  getSecuritySummary,
  SECURITY_EVENTS,
  SECURITY_PAGE_SIZE,
  type SecuritySummary,
} from '../api/security.ts'
import { messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { DataTable } from '../components/DataTable.tsx'
import { EmptyState } from '../components/EmptyState.tsx'
import { BanIcon, ClockIcon, PauseIcon, ShieldCheckIcon } from '../components/icons.tsx'
import { PageHeader } from '../components/PageHeader.tsx'
import { Pager } from '../components/Pager.tsx'
import { Tile } from '../components/Tile.tsx'
import { minutesAgo, toLocalMinute } from '../lib/localTime.ts'
import { actionText } from '../lib/policies.ts'
import { reasonText } from '../lib/reasons.ts'
import { useLatest } from '../lib/useLatest.ts'
import { useListParams } from '../lib/useListParams.ts'
import { useLoad, type Load } from '../lib/useLoad.ts'

const PERIODS = { '1': 'Last 24 hours', '7': 'Last 7 days', '30': 'Last 30 days' }
type Days = keyof typeof PERIODS
const when = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' })

/** What AgentPass stopped, and which agents it was. Every number opens the same rows in the audit log. */
export default function Security() {
  const { params, update } = useListParams()
  const chosen = params.get('days')
  // Trying again looks at the time until now, not until the first try.
  const [tries, setTries] = useState(0)
  const days: Days = chosen !== null && chosen in PERIODS ? (chosen as Days) : '1'
  return (
    <section>
      <PageHeader title="Security" text="Tool calls that were refused, limits that were reached, and suspended agents." />
      <div className="toolbar">
        <label className="search">
          <span>Period</span>
          <select value={days} onChange={(event) => update({ days: event.target.value === '1' ? null : event.target.value })}>
            {Object.entries(PERIODS).map(([value, text]) => (
              <option key={value} value={value}>
                {text}
              </option>
            ))}
          </select>
        </label>
      </div>
      <Report key={`${days}-${tries}`} days={Number(days)} onRetry={() => setTries(tries + 1)} />
    </section>
  )
}

function Report({ days, onRetry }: { days: number; onRetry: () => void }) {
  // One moment for the numbers and the links, so the audit log shows exactly what was counted.
  const [since] = useState(() => toLocalMinute(minutesAgo(days * 24 * 60)))
  const from = new Date(since).toISOString()
  const summary = useLoad((signal) => getSecuritySummary(from, signal))
  const inLog = (filter: Record<string, string>) =>
    `/audit?${new URLSearchParams({ ...filter, from: since }).toString()}`
  const number = (pick: (all: SecuritySummary) => number): Load<number> => ({
    ...summary,
    result: summary.result === null ? null : pick(summary.result),
  })

  return (
    <>
      {summary.error !== null ? (
        <Alert tone="error" onRetry={onRetry}>
          {summary.error}
        </Alert>
      ) : (
        <ul className="tiles">
          <Tile
            icon={<BanIcon />}
            title="Refused tool calls"
            text="The tool did nothing"
            to={inLog({ type: 'mcp.access_denied' })}
            load={number((all) => all.refusedCalls)}
            tone="error"
          />
          <Tile
            icon={<ClockIcon />}
            title="Limits reached"
            text="Minutes in which an agent was stopped"
            to={inLog({ type: 'agent.limit_reached' })}
            load={number((all) => all.limitsReached)}
            tone="warn"
          />
          <Tile
            icon={<PauseIcon />}
            title="Suspensions"
            text="Times an agent was suspended"
            to={inLog({ type: 'agent.suspended' })}
            load={number((all) => all.suspensions)}
            tone="warn"
          />
        </ul>
      )}
      {summary.result !== null && summary.result.agents.length > 0 && (
        <>
          <h2>Agents with the most refused calls</h2>
          <DataTable
            label="Agents with the most refused calls"
            rows={summary.result.agents}
            rowKey={(agent) => agent.agentId}
            columns={[
              {
                title: 'Agent',
                cell: (agent) =>
                  agent.agentName === null ? (
                    <span className="muted">Deleted agent</span>
                  ) : (
                    <Link className="row-link" to={`/agents/${agent.agentId}`}>
                      {agent.agentName}
                    </Link>
                  ),
              },
              { title: 'Refused calls', cell: (agent) => agent.count.toLocaleString() },
            ]}
            actions={(agent) => (
              <Link
                className="button"
                to={inLog({ type: 'mcp.access_denied', agentId: agent.agentId })}
                aria-label={`Show refused calls of ${agent.agentName ?? 'the deleted agent'} in the audit log`}
              >
                Show
              </Link>
            )}
            empty={null}
          />
        </>
      )}
      {/* The rows that were counted; when counting failed, they still show on their own. */}
      {(summary.result !== null || summary.error !== null) && <Events period={summary.result ?? { from }} />}
    </>
  )
}

function Events({ period }: { period: { from: string; to?: string } }) {
  const { params, page, update, goToPage } = useListParams()
  const type = params.get('type') ?? ''
  const [error, setError] = useState<string | null>(null)
  const [tries, setTries] = useState(0)
  const { result: events, loading } = useLatest(
    JSON.stringify([type, page, tries]),
    (signal) => getSecurityEvents(period, type, page, signal),
    (failure) => setError(messageOf(failure)),
  )

  return (
    <>
      <h2>What happened</h2>
      <div className="toolbar">
        <label className="search">
          <span>Event</span>
          <select
            value={type}
            onChange={(event) => {
              setError(null)
              update({ type: event.target.value })
            }}
          >
            <option value="">All of them</option>
            {SECURITY_EVENTS.map((name) => (
              <option key={name} value={name}>
                {eventText(name)}
              </option>
            ))}
          </select>
        </label>
      </div>
      {error !== null ? (
        <Alert
          tone="error"
          onRetry={() => {
            setError(null)
            setTries((count) => count + 1)
          }}
        >
          {error}
        </Alert>
      ) : (
        <>
          <DataTable
            label="Security events"
            rows={events?.items ?? null}
            rowKey={(event) => event.id}
            busy={loading}
            columns={[
              {
                title: 'Time',
                cell: (event) => <time dateTime={event.time}>{when.format(new Date(event.time))}</time>,
              },
              { title: 'Event', cell: (event) => eventText(event.type) },
              { title: 'Agent', cell: (event) => event.agentName ?? (event.agentId ? 'Deleted agent' : '—') },
              { title: 'Why', cell: why },
            ]}
            actions={(event) => (
              <Link
                className="button"
                to={`/audit?id=${event.id}`}
                aria-label={`Open ${eventText(event.type)} at ${when.format(new Date(event.time))} in the audit log`}
              >
                Open
              </Link>
            )}
            empty={
              <EmptyState
                icon={<ShieldCheckIcon />}
                title="Nothing was stopped."
                text="No agent was refused, over its limit or suspended in this time."
              />
            }
          />
          {events && (
            <Pager
              page={page}
              pageSize={SECURITY_PAGE_SIZE}
              total={events.total}
              onPage={goToPage}
              previous="Newer"
              next="Older"
            />
          )}
        </>
      )}
    </>
  )
}

/** "Book appointments: a policy does not allow it at this time"; for a suspension, what the administrator wrote. */
function why({ type, details }: AuditRow) {
  const text = (key: string) => (typeof details[key] === 'string' ? details[key] : null)
  const reason = text('reason')
  if (type === 'agent.suspended') {
    return reason ?? '—'
  }
  const tool = text('tool')
  const words = type === 'agent.limit_reached' ? `More than ${String(details.per_minute)} calls in a minute` : reasonText(reason ?? '—')
  return (
    <span>
      {words}
      {tool !== null && <span className="second-line">{actionText(tool)}</span>}
    </span>
  )
}
