import { useEffect, useEffectEvent, useState } from 'react'

const PAUSE_MS = 300

interface EmailSearchProps {
  label: string
  /** The search in the address. */
  value: string
  onSearch: (email: string) => void
}

/** A search field for an email address: searches after a short pause in the typing, not at every letter. */
export function EmailSearch({ label, value, onSearch }: EmailSearchProps) {
  const [input, setInput] = useState(value)
  const [asked, setAsked] = useState(value)
  const [shown, setShown] = useState(value)
  // The address changed and this field did not ask for it (the Back button): follow it.
  if (value !== shown) {
    setShown(value)
    if (value !== asked) {
      setAsked(value)
      setInput(value)
    }
  }

  const search = useEffectEvent((email: string) => {
    setAsked(email)
    onSearch(email)
  })
  useEffect(() => {
    const wanted = input.trim()
    if (wanted === value) {
      return undefined
    }
    const timer = window.setTimeout(() => search(wanted), PAUSE_MS)
    return () => window.clearTimeout(timer)
  }, [input, value])

  return (
    <label className="search">
      <span>{label}</span>
      <input
        type="search"
        value={input}
        onChange={(event) => setInput(event.target.value)}
        placeholder="name@example.com"
        autoComplete="off"
        spellCheck={false}
        maxLength={320}
      />
    </label>
  )
}
