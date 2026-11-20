import { useEffect, useState } from 'react'
import { messageOf } from '../api/client.ts'
import { getOptions, type Options } from '../api/clients.ts'

/** The scopes and grant types the app form offers, from the server (never hard-coded here). */
export function useOptions(): { options: Options | null; error: string | null } {
  const [state, setState] = useState<{ options: Options | null; error: string | null }>({
    options: null,
    error: null,
  })

  useEffect(() => {
    const controller = new AbortController()
    getOptions(controller.signal)
      .then((options) => {
        if (!controller.signal.aborted) {
          setState({ options, error: null })
        }
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setState({ options: null, error: messageOf(error) })
        }
      })
    return () => controller.abort()
  }, [])

  return state
}
