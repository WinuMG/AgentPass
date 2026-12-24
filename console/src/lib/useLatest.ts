import { useEffect, useEffectEvent, useState } from 'react'

/**
 * Loads something, and again each time `key` changes. A newer request cancels the older one, so an old answer never
 * replaces a newer one; a failed one leaves what was on the screen.
 */
export function useLatest<T>(
  key: string,
  load: (signal: AbortSignal) => Promise<T>,
  onError: (error: unknown) => void,
): { result: T | null; loading: boolean } {
  const [loaded, setLoaded] = useState<{ key: string; result: T | null } | null>(null)
  const start = useEffectEvent(load)
  const failed = useEffectEvent(onError)

  useEffect(() => {
    const controller = new AbortController()
    start(controller.signal)
      .then((result) => !controller.signal.aborted && setLoaded({ key, result }))
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          failed(error)
          setLoaded((previous) => ({ key, result: previous?.result ?? null }))
        }
      })
    return () => controller.abort()
  }, [key])

  return { result: loaded?.result ?? null, loading: loaded?.key !== key }
}
