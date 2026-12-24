import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ApiError, messageOf } from '../api/client.ts'
import { CODE_MISSING, TOTP_QR_URL, confirmTotp, readCode, startTotpSetup, type TotpSetup } from '../api/totp.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { CodeField } from '../components/CodeField.tsx'
import { Spinner } from '../components/icons.tsx'
import { ROUTES, loginThen } from '../routes.ts'

type State =
  | { kind: 'loading' }
  | { kind: 'ready'; setup: TotpSetup }
  | { kind: 'reauth' }
  | { kind: 'failed'; message: string }

/** Turn on 2-step verification: scan the QR code (or type the secret), then confirm with the first code. */
export default function TotpSetupPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [code, setCode] = useState('')
  const [error, setError] = useState<string>()
  const [submitting, setSubmitting] = useState(false)

  useEffect(() => {
    let active = true
    startTotpSetup()
      .then((setup) => active && setState({ kind: 'ready', setup }))
      .catch((err: unknown) => {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(loginThen(ROUTES.totpSetup), { replace: true })
        } else if (err instanceof ApiError && err.code === 'reauth_required') {
          setState({ kind: 'reauth' })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    // React runs effects twice in development (StrictMode): the second start simply replaces the first secret.
    return () => {
      active = false
    }
  }, [navigate])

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
      await confirmTotp(digits)
      navigate(`${ROUTES.account}?totp=on`, { replace: true })
    } catch (err) {
      if (err instanceof ApiError && err.code === 'setup_expired') {
        setState({ kind: 'failed', message: messageOf(err) })
      } else {
        setError(messageOf(err))
      }
      setCode('')
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout title="Turn on 2-step verification" subtitle="Protect your account with a code from your phone.">
      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'reauth' && (
        <Alert tone="error">
          For your security, please log in again to turn on 2-step verification.{' '}
          <Link to={`${loginThen(ROUTES.totpSetup)}&reauth`}>Log in again</Link>
        </Alert>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'ready' && (
        <>
          <ol className="steps">
            <li>Open Google Authenticator (or any authenticator app) and add an account.</li>
            <li>Scan this QR code:</li>
          </ol>
          <img className="qr" src={TOTP_QR_URL} alt="QR code for your authenticator app" width={240} height={240} />
          <p className="muted">
            Cannot scan it? Type this key instead: <code className="secret">{state.setup.secret}</code>
          </p>
          {error !== undefined && <Alert tone="error">{error}</Alert>}
          <form method="post" onSubmit={handleSubmit} noValidate>
            <CodeField id="code" label="Code from the app" value={code} onChange={setCode} />
            <button type="submit" disabled={submitting}>
              {submitting && <Spinner />}
              {submitting ? 'Checking…' : 'Turn on'}
            </button>
          </form>
        </>
      )}
      <p className="alt">
        <Link to={ROUTES.account}>Back to your account</Link>
      </p>
    </AuthLayout>
  )
}
