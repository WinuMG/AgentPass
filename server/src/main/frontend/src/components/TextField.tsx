import type { InputHTMLAttributes } from 'react'

interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'id' | 'onChange'> {
  id: string
  label: string
  value: string
  onChange: (value: string) => void
  /** Shown under the field in red, and linked to it for screen readers. */
  error?: string
  /** Shown under the field in grey. */
  hint?: string
}

/** A labelled input with optional hint and error text. */
export function TextField({ id, label, value, onChange, error, hint, ...inputProps }: TextFieldProps) {
  const hintId = hint === undefined ? undefined : `${id}-hint`
  const errorId = error === undefined ? undefined : `${id}-error`
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined

  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input
        {...inputProps}
        id={id}
        name={id}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        className={error === undefined ? undefined : 'invalid'}
        aria-invalid={error !== undefined}
        aria-describedby={describedBy}
      />
      {hint !== undefined && (
        <p id={hintId} className="hint">
          {hint}
        </p>
      )}
      {error !== undefined && (
        <p id={errorId} className="field-error">
          {error}
        </p>
      )}
    </div>
  )
}
