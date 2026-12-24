import { useState } from 'react'
import { messageOf } from '../api/client.ts'
import { getOptions, type Options } from '../api/clients.ts'
import { useLatest } from '../lib/useLatest.ts'

/** The scopes and grant types the app form offers, from the server (never hard-coded here). */
export function useOptions(): { options: Options | null; error: string | null } {
  const [error, setError] = useState<string | null>(null)
  const { result: options } = useLatest('options', getOptions, (problem) => setError(messageOf(problem)))
  return { options, error }
}
