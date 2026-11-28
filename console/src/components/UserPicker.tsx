import { useEffect, useRef, useState, type ReactNode } from 'react'
import { messageOf } from '../api/client.ts'
import { searchUsers, type UserView } from '../api/users.ts'

const SEARCH_DELAY_MS = 300

/** The chosen account: from a search, or from the URL (where only the id and email are known). */
export type PickedUser = Pick<UserView, 'id' | 'email'>

interface UserPickerProps {
  id: string
  /** "Owner", "User": the field says "<label> (search by email)". */
  label: string
  value: PickedUser | null
  onChange: (user: UserView | null) => void
  inputRef?: (element: HTMLInputElement | null) => void
  invalid?: boolean
  describedBy?: string
  /** Whether disabled accounts can be picked (an agent's owner cannot be one; their history can be searched). */
  allowDisabled?: boolean
  className?: string
  children?: ReactNode
}

/**
 * Find an account by email: debounced, and a newer search cancels the older one. After a pick, focus moves to
 * "Change"; after "Change", back to the search box, so keyboard users never lose their place.
 */
export function UserPicker({
  id,
  label,
  value,
  onChange,
  inputRef,
  invalid,
  describedBy,
  allowDisabled = false,
  className = 'field',
  children,
}: UserPickerProps) {
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<UserView[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const input = useRef<HTMLInputElement | null>(null)
  const change = useRef<HTMLButtonElement | null>(null)
  const moveFocus = useRef(false)

  useEffect(() => {
    const search = query.trim()
    if (value || search.length < 2) {
      return undefined
    }
    const controller = new AbortController()
    const timer = window.setTimeout(() => {
      searchUsers(search, 0, controller.signal)
        .then((page) => {
          if (!controller.signal.aborted) {
            setResults(page.items)
            setError(null)
          }
        })
        .catch((failure: unknown) => {
          if (!controller.signal.aborted) {
            setError(messageOf(failure))
          }
        })
    }, SEARCH_DELAY_MS)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [query, value])

  useEffect(() => {
    if (moveFocus.current) {
      moveFocus.current = false
      ;(value ? change.current : input.current)?.focus()
    }
  }, [value])

  if (value) {
    return (
      <div className={className}>
        <span className="label" id={`${id}-label`}>
          {label}
        </span>
        <p className="chosen" aria-labelledby={`${id}-label`}>
          <strong>{value.email}</strong>{' '}
          <button
            ref={change}
            type="button"
            className="button"
            onClick={() => {
              moveFocus.current = true
              onChange(null)
            }}
          >
            Change
          </button>
        </p>
        {children}
      </div>
    )
  }
  return (
    <div className={className}>
      <label htmlFor={id}>{label} (search by email)</label>
      <input
        id={id}
        ref={(element) => {
          input.current = element
          inputRef?.(element)
        }}
        type="search"
        value={query}
        onChange={(event) => {
          setQuery(event.target.value)
          if (event.target.value.trim().length < 2) {
            setResults(null)
          }
        }}
        autoComplete="off"
        spellCheck={false}
        maxLength={320}
        aria-invalid={invalid ? true : undefined}
        aria-describedby={describedBy}
      />
      {error && <p className="field-error">{error}</p>}
      {results && results.length === 0 && <p className="muted">No account matches.</p>}
      {results && results.length > 0 && (
        <ul className="plain-list owner-results" aria-label="Matching accounts">
          {results.map((user) => (
            <li key={user.id}>
              <button
                type="button"
                className="button"
                disabled={user.disabled && !allowDisabled}
                onClick={() => {
                  moveFocus.current = true
                  onChange(user)
                  setQuery('')
                  setResults(null)
                }}
              >
                {user.email}
                {user.disabled && ' (disabled)'}
              </button>
            </li>
          ))}
        </ul>
      )}
      {children}
    </div>
  )
}
