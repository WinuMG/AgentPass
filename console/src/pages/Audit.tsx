import { useEffect, useEffectEvent, useId, useRef, useState } from 'react'
import { listAgents, type AgentView } from '../api/agents.ts'
import {
  AUDIT_PAGE_SIZE,
  eventText,
  getAuditOptions,
  RESULT_TEXT,
  searchAudit,
  type AuditFilter,
  type AuditOptions,
  type AuditRow,
} from '../api/audit.ts'
import { ApiError, messageOf } from '../api/client.ts'
import type { Page } from '../api/users.ts'
import { Alert } from '../components/Alert.tsx'
import { Pager } from '../components/Pager.tsx'
import { UserPicker } from '../components/UserPicker.tsx'
import { useListParams } from '../lib/useListParams.ts'

const REFRESH_MS = 5000
const FILTER_PARAMS = ['id', 'type', 'userId', 'user', 'agentId', 'from', 'to', 'result'] as const
const LOCAL_MINUTE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/
const time = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' })
const clock = new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' })

interface Loaded {
  key: string
  filterKey: string
  result: Page<AuditRow> | null
  at: Date | null
}

/**
 * The audit log (FR-15): who did what, when, from where, and whether it worked. Every filter lives in the URL, so a
 * view can be shared or bookmarked. Denied and blocked rows are red, failures amber, always with words as well.
 */
export default function Audit() {
  const ids = useId()
  const { params, page, update, goToPage, clear } = useListParams()
  // A link to one event: it opens at once, and no other filter counts.
  const id = params.get('id') ?? ''
  const type = params.get('type') ?? ''
  const userId = params.get('userId') ?? ''
  const userEmail = params.get('user') ?? ''
  const agentId = params.get('agentId') ?? ''
  const from = params.get('from') ?? ''
  const to = params.get('to') ?? ''
  const result = params.get('result') ?? ''

  const [options, setOptions] = useState<AuditOptions | null>(null)
  const [agents, setAgents] = useState<AgentView[] | null>(null)
  const [setupError, setSetupError] = useState<string | null>(null)
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [tick, setTick] = useState(0)
  const [auto, setAuto] = useState(false)
  const [selected, setSelected] = useState<AuditRow | null>(null)
  /** The linked event that opened by itself: once, so a refresh does not open it again. */
  const openedLink = useRef<string | undefined>(undefined)
  const detailButtons = useRef(new Map<number, HTMLButtonElement>())
  const panelTitle = useRef<HTMLHeadingElement | null>(null)
  const pageTitle = useRef<HTMLHeadingElement | null>(null)

  // The datetime-local fields are the admin's own time; the server gets instants. "To" includes its whole minute.
  const fromIso = localToIso(from, false)
  const toIso = localToIso(to, true)
  const rangeError =
    fromIso === null || toIso === null
      ? 'Enter a full date and time.'
      : fromIso && toIso && fromIso > toIso
        ? '“To” is before “From”.'
        : null
  const filter: AuditFilter =
    id !== '' ? { id } : { type, userId, agentId, from: fromIso ?? undefined, to: toIso ?? undefined, result }
  const filterKey = JSON.stringify([filter, page])
  const requestKey = JSON.stringify([filterKey, tick])
  const loading = rangeError === null && loaded?.key !== requestKey
  // Only a new search dims the table; a refresh of the same one swaps the rows in quietly.
  const searching = rangeError === null && loaded?.filterKey !== filterKey
  const rows = loaded?.filterKey === filterKey ? loaded.result : null
  const filtered = FILTER_PARAMS.some((name) => params.get(name))

  useEffect(() => {
    const controller = new AbortController()
    const failed = (error: unknown) => !controller.signal.aborted && setSetupError(messageOf(error))
    getAuditOptions(controller.signal)
      .then((found) => !controller.signal.aborted && setOptions(found))
      .catch(failed)
    listAgents(controller.signal)
      .then((found) => !controller.signal.aborted && setAgents(found))
      .catch(failed)
    return () => controller.abort()
  }, [])

  // A newer request cancels the older one, so an old answer never replaces a newer one.
  useEffect(() => {
    if (rangeError !== null) {
      return undefined
    }
    const controller = new AbortController()
    const wanted: AuditFilter = JSON.parse(filterKey)[0] as AuditFilter
    searchAudit(wanted, page, controller.signal)
      .then((found) => {
        if (!controller.signal.aborted) {
          setLoaded({ key: requestKey, filterKey, result: found, at: new Date() })
          if (wanted.id !== undefined && wanted.id !== openedLink.current) {
            setSelected(found.items[0] ?? null)
          }
          openedLink.current = wanted.id
          setLoadError(null)
        }
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setLoadError(searchError(error))
          // A failed refresh keeps the rows on screen; a failed new search shows none rather than the old ones.
          setLoaded((previous) =>
            previous?.filterKey === filterKey
              ? { ...previous, key: requestKey }
              : { key: requestKey, filterKey, result: null, at: null },
          )
        }
      })
    return () => controller.abort()
  }, [filterKey, page, requestKey, rangeError])

  // Auto-refresh: the next request starts 5 s after the last one ended (never two at once), and waits while the
  // tab is hidden; coming back refreshes at once.
  useEffect(() => {
    if (!auto || loading) {
      return undefined
    }
    let waitingForTab = false
    const refresh = () => setTick((count) => count + 1)
    const timer = window.setTimeout(() => {
      if (document.visibilityState === 'hidden') {
        waitingForTab = true
      } else {
        refresh()
      }
    }, REFRESH_MS)
    const onVisibility = () => {
      if (waitingForTab && document.visibilityState === 'visible') {
        waitingForTab = false
        refresh()
      }
    }
    document.addEventListener('visibilitychange', onVisibility)
    return () => {
      window.clearTimeout(timer)
      document.removeEventListener('visibilitychange', onVisibility)
    }
  }, [auto, loading, requestKey])

  // The side panel: focus goes in when it opens, Escape closes it.
  const selectedId = selected?.id
  useEffect(() => {
    if (selectedId !== undefined) {
      panelTitle.current?.focus()
    }
  }, [selectedId])

  function close() {
    if (selectedId === undefined) {
      return
    }
    setSelected(null)
    // Back to the row's "Details" button; if that row has scrolled off this page, to the page title.
    ;(detailButtons.current.get(selectedId) ?? pageTitle.current)?.focus()
  }

  const onKey = useEffectEvent((event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      close()
    }
  })
  useEffect(() => {
    if (selectedId === undefined) {
      return undefined
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [selectedId])

  const knownAgent = agents?.some((agent) => agent.id === agentId) ?? true

  return (
    <section>
      <header className="page-header">
        <h1 ref={pageTitle} tabIndex={-1}>
          Audit log
        </h1>
        <p className="muted">Every login, token, agent action and approval. Nothing here can be changed or deleted.</p>
      </header>

      {setupError && <Alert tone="error">{setupError}</Alert>}

      {id !== '' && (
        <div className="toolbar">
          <span>Only one event is shown.</span>
          <button
            type="button"
            className="button"
            onClick={() => {
              setSelected(null)
              clear()
            }}
          >
            Show all events
          </button>
        </div>
      )}

      <search className="toolbar audit-filters" aria-label="Filter the audit log" hidden={id !== ''}>
        <label className="search">
          <span>Event</span>
          <select value={type} onChange={(event) => update({ type: event.target.value })}>
            <option value="">All events</option>
            {type && !options?.types.includes(type) && <option value={type}>{eventText(type)}</option>}
            {options?.types.map((name) => (
              <option key={name} value={name}>
                {eventText(name)}
              </option>
            ))}
          </select>
        </label>

        <UserPicker
          id={`${ids}-user`}
          label="User"
          className="search user-filter"
          allowDisabled
          value={userId ? { id: userId, email: userEmail || 'Chosen account' } : null}
          onChange={(user) => update({ userId: user?.id ?? null, user: user?.email ?? null })}
        />

        <label className="search">
          <span>Agent</span>
          <select value={agentId} onChange={(event) => update({ agentId: event.target.value })}>
            <option value="">All agents</option>
            {agentId && !knownAgent && <option value={agentId}>Deleted agent</option>}
            {agents?.map((agent) => (
              <option key={agent.id} value={agent.id}>
                {agent.name} ({agent.clientId})
              </option>
            ))}
          </select>
        </label>

        <label className="search">
          <span>From</span>
          <input
            type="datetime-local"
            value={from}
            max={to || undefined}
            onChange={(event) => update({ from: event.target.value })}
            aria-invalid={rangeError && from ? true : undefined}
            aria-describedby={rangeError ? `${ids}-range` : undefined}
          />
        </label>
        <label className="search">
          <span>To</span>
          <input
            type="datetime-local"
            value={to}
            min={from || undefined}
            onChange={(event) => update({ to: event.target.value })}
            aria-invalid={rangeError && to ? true : undefined}
            aria-describedby={rangeError ? `${ids}-range` : undefined}
          />
        </label>

        <label className="search">
          <span>Result</span>
          <select value={result} onChange={(event) => update({ result: event.target.value })}>
            <option value="">Any result</option>
            {options?.results.map((name) => (
              <option key={name} value={name}>
                {RESULT_TEXT[name] ?? name}
              </option>
            ))}
          </select>
        </label>

        <button
          type="button"
          className="button"
          disabled={!filtered}
          onClick={clear}
        >
          Clear filters
        </button>
      </search>

      {rangeError && (
        <p className="field-error audit-range" id={`${ids}-range`} role="alert">
          {rangeError}
        </p>
      )}

      <div className="toolbar audit-status">
        <label className="check switch">
          <input type="checkbox" role="switch" checked={auto} aria-checked={auto} onChange={(event) => {
            setAuto(event.target.checked)
            if (event.target.checked) {
              setTick((count) => count + 1)
            }
          }} />
          <span>Auto-refresh every 5 seconds</span>
        </label>
        <button type="button" className="button" disabled={loading} onClick={() => setTick((count) => count + 1)}>
          Refresh now
        </button>
        {loaded?.at && rows && <span className="muted">Updated {clock.format(loaded.at)}</span>}
        {rows && (
          <span className="muted" aria-live="polite">
            {rows.total === 1 ? '1 event' : `${rows.total} events`}
          </span>
        )}
      </div>

      {loadError && <Alert tone="error">{loadError}</Alert>}

      <div className={`audit-body${selected ? ' with-panel' : ''}`}>
        <div className="table-wrap" aria-busy={searching}>
          <table>
            <thead>
              <tr>
                <th scope="col">Time</th>
                <th scope="col">Event</th>
                <th scope="col">User</th>
                <th scope="col">Agent</th>
                <th scope="col">Scopes</th>
                <th scope="col">IP</th>
                <th scope="col">Result</th>
                <th scope="col">
                  <span className="visually-hidden">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {rows?.items.map((row) => (
                <tr
                  key={row.id}
                  className={`result-${row.result}${selected?.id === row.id ? ' selected' : ''}`}
                  data-testid={`audit-row-${row.id}`}
                >
                  <th scope="row">
                    <time dateTime={row.time}>{time.format(new Date(row.time))}</time>
                  </th>
                  <td>
                    {eventText(row.type)} <code className="muted">{row.type}</code>
                  </td>
                  <td className="email">{userText(row)}</td>
                  <td>{agentText(row)}</td>
                  <td className="wrap">{row.scopes.length > 0 ? row.scopes.join(' ') : '—'}</td>
                  <td>{row.ip ?? '—'}</td>
                  <td>
                    <span className={`badge result-${row.result}`}>{RESULT_TEXT[row.result] ?? row.result}</span>
                  </td>
                  <td className="row-actions">
                    <button
                      type="button"
                      className="button"
                      ref={(element) => {
                        if (element) {
                          detailButtons.current.set(row.id, element)
                        } else {
                          detailButtons.current.delete(row.id)
                        }
                      }}
                      aria-expanded={selected?.id === row.id}
                      aria-controls={selected?.id === row.id ? `${ids}-panel` : undefined}
                      aria-label={`Details of ${eventText(row.type)} at ${time.format(new Date(row.time))}`}
                      onClick={() => (selected?.id === row.id ? close() : setSelected(row))}
                    >
                      Details
                    </button>
                  </td>
                </tr>
              ))}
              {!rows && loading && (
                <tr>
                  <td colSpan={8} className="muted">
                    Loading…
                  </td>
                </tr>
              )}
              {rows && rows.items.length === 0 && (
                <tr>
                  <td colSpan={8} className="muted">
                    {filtered ? 'No event matches these filters.' : 'Nothing has happened yet.'}
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        {selected && (
          <aside className="side-panel" id={`${ids}-panel`} aria-labelledby={`${ids}-panel-title`}>
            <div className="side-panel-head">
              <h2 id={`${ids}-panel-title`} ref={panelTitle} tabIndex={-1}>
                {eventText(selected.type)}
              </h2>
              <button type="button" className="button" onClick={close}>
                Close
              </button>
            </div>
            <dl className="facts">
              <dt>Event</dt>
              <dd>
                <code>{selected.type}</code>
              </dd>
              <dt>Time</dt>
              <dd>
                <time dateTime={selected.time}>{time.format(new Date(selected.time))}</time>
                <br />
                <code className="muted">{selected.time}</code>
              </dd>
              <dt>Result</dt>
              <dd>
                <span className={`badge result-${selected.result}`}>
                  {RESULT_TEXT[selected.result] ?? selected.result}
                </span>
              </dd>
              <dt>User</dt>
              <dd>
                {userText(selected)}
                {selected.userId && <code className="muted block">{selected.userId}</code>}
              </dd>
              <dt>Agent</dt>
              <dd>
                {agentText(selected)}
                {selected.agentId && <code className="muted block">{selected.agentId}</code>}
              </dd>
              <dt>Client</dt>
              <dd>{selected.clientId ? <code>{selected.clientId}</code> : '—'}</dd>
              <dt>Scopes</dt>
              <dd>{selected.scopes.length > 0 ? selected.scopes.join(' ') : '—'}</dd>
              <dt>IP</dt>
              <dd>{selected.ip ?? '—'}</dd>
              <dt>Request</dt>
              <dd>{selected.correlationId ? <code>{selected.correlationId}</code> : '—'}</dd>
            </dl>
            <h3>Details</h3>
            {Object.keys(selected.details).length === 0 ? (
              <p className="muted">No details.</p>
            ) : (
              <dl className="facts">
                {Object.entries(selected.details).map(([key, value]) => (
                  <div className="fact" key={key}>
                    <dt>
                      <code>{key}</code>
                    </dt>
                    <dd>{detailText(value)}</dd>
                  </div>
                ))}
              </dl>
            )}
            <div className="actions">
              {selected.userId && selected.userId !== userId && (
                <button
                  type="button"
                  className="button"
                  onClick={() =>
                    update({ id: null, userId: selected.userId, user: selected.userEmail ?? 'Deleted account' })
                  }
                >
                  Only this user
                </button>
              )}
              {selected.agentId && selected.agentId !== agentId && (
                <button
                  type="button"
                  className="button"
                  onClick={() => update({ id: null, agentId: selected.agentId })}
                >
                  Only this agent
                </button>
              )}
            </div>
          </aside>
        )}
      </div>

      {rows && (
        <Pager page={page} pageSize={AUDIT_PAGE_SIZE} total={rows.total} onPage={goToPage} previous="Newer" next="Older" />
      )}
    </section>
  )
}

/** A datetime-local value as an ISO instant; undefined when empty, null when it is not a full date and time. */
function localToIso(value: string, endOfMinute: boolean): string | undefined | null {
  if (!value) {
    return undefined
  }
  if (!LOCAL_MINUTE.test(value)) {
    return null
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return null
  }
  if (endOfMinute) {
    date.setSeconds(59, 999)
  }
  return date.toISOString()
}

function userText(row: AuditRow): string {
  return row.userEmail ?? (row.userId ? 'Deleted account' : '—')
}

function agentText(row: AuditRow): string {
  return row.agentName ?? (row.agentId ? 'Deleted agent' : '—')
}

function detailText(value: unknown): string {
  if (typeof value === 'string') {
    return value
  }
  if (Array.isArray(value)) {
    return value.map(String).join(', ')
  }
  return JSON.stringify(value)
}

/** A bad filter (someone edited the URL) is named; anything else gets the usual safe message. */
function searchError(error: unknown): string {
  if (error instanceof ApiError && error.status === 400 && error.problem.errors) {
    return `This filter cannot be used: ${Object.values(error.problem.errors).join(' ')}`
  }
  return messageOf(error)
}
