import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import { cleanCode, verifyLoginCode } from '../api/totp.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { TextField } from '../components/TextField.tsx'
import { ShieldCheckIcon, Spinner } from '../components/icons.tsx'
import { ROUTES } from '../routes.ts'
import { useGoNext } from '../useGoNext.ts'

/** The second step of a password login: the 6-digit code from the authenticator app. */
export default function MfaPage() {
  const navigate = useNavigate()
  const goNext = useGoNext()
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [submitting, setSubmitting] = useState(false)

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const digits = cleanCode(code)
    if (!/^\d{6}$/.test(digits)) {
      setError('Enter the 6-digit code from your authenticator app.')
      return
    }
    setError(undefined)
    setSubmitting(true)
    try {
      const { next } = await verifyLoginCode(digits)
      goNext(next)
    } catch (err) {
      if (err instanceof ApiError && (err.code === 'mfa_restart' || err.code === 'mfa_expired')) {
        navigate(`${ROUTES.login}?mfa=${err.code === 'mfa_restart' ? 'restart' : 'expired'}`, { replace: true })
        return
      }
      setError(messageOf(err))
      setCode('')
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout title="2-step verification" subtitle="Open your authenticator app and enter the 6-digit code.">
      {error !== undefined && <Alert tone="error">{error}</Alert>}
      <form method="post" onSubmit={handleSubmit} noValidate>
        <TextField
          id="code"
          label="Code"
          inputMode="numeric"
          autoComplete="one-time-code"
          pattern="[0-9 ]{6,7}"
          maxLength={7}
          placeholder="123 456"
          required
          value={code}
          onChange={setCode}
          icon={<ShieldCheckIcon />}
        />
        <button type="submit" disabled={submitting}>
          {submitting && <Spinner />}
          {submitting ? 'Checking…' : 'Continue'}
        </button>
      </form>
      <p className="alt">
        Lost your phone? Ask your administrator to reset 2-step verification. <Link to={ROUTES.login}>Back</Link>
      </p>
    </AuthLayout>
  )
}
