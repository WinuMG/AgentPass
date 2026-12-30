import { useState } from 'react'
import { messageOf } from '../api/client.ts'
import { useLatest } from './useLatest.ts'

export interface Load<T> {
  /** null while it loads, and when it failed. */
  result: T | null
  error: string | null
  retry: () => void
}

/** Loads one thing of a page on its own: when it fails, only its own place says so and can try again. */
export function useLoad<T>(load: (signal: AbortSignal) => Promise<T>): Load<T> {
  const [tries, setTries] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const { result, loading } = useLatest(String(tries), load, (failure) => setError(messageOf(failure)))
  return {
    result,
    error: loading ? null : error,
    retry: () => {
      setError(null)
      setTries((count) => count + 1)
    },
  }
}
