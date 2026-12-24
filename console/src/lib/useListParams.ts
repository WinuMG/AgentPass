import { useCallback } from 'react'
import { useSearchParams } from 'react-router'

type Changes = Record<string, string | null>

/**
 * The search, filters and page of a list, kept in the address so a view can be reloaded and shared. Going to another
 * page is a step that the browser's Back button undoes; typing and filtering are not.
 */
export function useListParams() {
  const [params, setParams] = useSearchParams()

  const change = useCallback(
    (changes: Changes, replace: boolean) =>
      setParams(
        (current) => {
          const next = new URLSearchParams(current)
          for (const [name, value] of Object.entries(changes)) {
            if (value) {
              next.set(name, value)
            } else {
              next.delete(name)
            }
          }
          return next
        },
        { replace },
      ),
    [setParams],
  )
  /** An empty value removes the parameter. A new search or filter starts at the first page again. */
  const update = useCallback((changes: Changes) => change({ page: null, ...changes }, true), [change])
  const goToPage = useCallback((page: number) => change({ page: page > 0 ? String(page) : null }, false), [change])
  const clear = useCallback(() => setParams(new URLSearchParams(), { replace: true }), [setParams])

  const number = Number.parseInt(params.get('page') ?? '', 10)
  const page = Number.isSafeInteger(number) && number > 0 ? number : 0
  return { params, page, update, goToPage, clear }
}
