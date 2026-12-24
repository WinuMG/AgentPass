import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import { CODE_MISSING, readCode, verifyLoginCode } from '../api/totp.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { CodeField } from '../components/CodeField.tsx'
import { Spinner } from '../components/icons.tsx'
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
    const digits = readCode(code)
    if (digits === null) {
      setError(CODE_MISSING)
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
        <CodeField id="code" label="Code" value={code} onChange={setCode} />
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
