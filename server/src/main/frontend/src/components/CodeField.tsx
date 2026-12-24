import { ShieldCheckIcon } from './icons.tsx'
import { TextField } from './TextField.tsx'

interface CodeFieldProps {
  id: string
  label: string
  value: string
  onChange: (value: string) => void
}

/** The field for the 6-digit code of an authenticator app. */
export function CodeField(props: CodeFieldProps) {
  return (
    <TextField
      {...props}
      inputMode="numeric"
      autoComplete="one-time-code"
      pattern="[0-9 ]{6,7}"
      maxLength={7}
      placeholder="123 456"
      required
      icon={<ShieldCheckIcon />}
    />
  )
}
