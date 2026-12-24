import { useEffect, useId, useRef, useState } from 'react'
import { problemToFields, type FieldErrors } from './forms.ts'

/**
 * The saving side of a form: one save at a time, and a refusal shown next to the field it is about, with the focus on
 * the first one.
 *
 * @param fields the form's fields, in the order they appear
 */
export function useFieldErrors<F extends string>(fields: readonly F[]) {
  const ids = useId()
  const [errors, setErrors] = useState<FieldErrors<F>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const saving = useRef(false)
  const targets = useRef<Partial<Record<F, HTMLElement | null>>>({})
  const [refusals, setRefusals] = useState(0)

  useEffect(() => {
    if (refusals === 0) {
      return
    }
    const first = fields.find((field) => errors[field])
    if (first) {
      targets.current[first]?.focus()
    }
  }, [refusals, errors, fields])

  /** `lines` and `byCode` as for problemToFields. */
  async function save(
    run: () => Promise<void>,
    lines: Partial<Record<F, number[]>>,
    byCode: Partial<Record<string, F>> = {},
  ) {
    if (saving.current) {
      return
    }
    saving.current = true
    setBusy(true)
    setErrors({})
    setFormError(null)
    try {
      await run()
    } catch (error) {
      const mapped = problemToFields(error, fields, lines, byCode)
      setErrors(mapped.fields)
      setFormError(mapped.message)
      setRefusals((count) => count + 1)
    } finally {
      saving.current = false
      setBusy(false)
    }
  }

  /** Which element gets the focus for this field. */
  const target = (field: F) => (element: HTMLElement | null) => {
    targets.current[field] = element
  }

  const describedBy = (field: F, hasHint = false) =>
    [errors[field] ? `${ids}-${field}-error` : null, hasHint ? `${ids}-${field}-hint` : null].filter(Boolean).join(' ') ||
    undefined

  const errorFor = (field: F) =>
    errors[field] && (
      <ul className="field-error" id={`${ids}-${field}-error`}>
        {errors[field].map((text) => (
          <li key={text}>{text}</li>
        ))}
      </ul>
    )

  return { ids, errors, formError, busy, save, target, describedBy, errorFor }
}
