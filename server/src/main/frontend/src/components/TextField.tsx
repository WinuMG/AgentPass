import { useState, type InputHTMLAttributes, type ReactNode } from 'react'
import { EyeIcon, EyeOffIcon } from './icons.tsx'

interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'id' | 'onChange'> {
  id: string
  label: string
  value: string
  onChange: (value: string) => void
  /** Shown under the field in red, and linked to it for screen readers. */
  error?: string
  /** Shown under the field in grey. */
  hint?: string
  /** A decorative icon at the start of the input. */
  icon?: ReactNode
}

/** A labelled input with optional icon, hint and error text. Password fields get a show/hide button. */
export function TextField({ id, label, value, onChange, error, hint, icon, type, ...inputProps }: TextFieldProps) {
  const [revealed, setRevealed] = useState(false)
  const hintId = hint === undefined ? undefined : `${id}-hint`
  const errorId = error === undefined ? undefined : `${id}-error`
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined
  const isPassword = type === 'password'
  const classes = [
    error === undefined ? undefined : 'invalid',
    icon === undefined ? undefined : 'has-icon',
    isPassword ? 'has-action' : undefined,
  ].filter(Boolean)

  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <div className="input-wrap">
        {icon !== undefined && <span className="input-icon">{icon}</span>}
        <input
          {...inputProps}
          id={id}
          name={id}
          type={isPassword && revealed ? 'text' : type}
          value={value}
          onChange={(event) => onChange(event.target.value)}
          className={classes.length === 0 ? undefined : classes.join(' ')}
          aria-invalid={error !== undefined}
          aria-describedby={describedBy}
        />
        {isPassword && (
          <button
            type="button"
            className="reveal"
            onClick={() => setRevealed((shown) => !shown)}
            aria-label={revealed ? 'Hide password' : 'Show password'}
            aria-controls={id}
          >
            {revealed ? <EyeOffIcon /> : <EyeIcon />}
          </button>
        )}
      </div>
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
