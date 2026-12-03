import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { login, type LoginTarget } from '../api/auth.ts'
import { messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { TextField } from '../components/TextField.tsx'
import { FingerprintIcon, LockIcon, MailIcon, Spinner } from '../components/icons.tsx'
import { PasskeyError, isAutofillSupported, isPasskeySupported, signInWithPasskey } from '../lib/passkey.ts'
import { ROUTES } from '../routes.ts'
import { useGoNext } from '../useGoNext.ts'

export default function LoginPage() {
  const [params] = useSearchParams()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [submitting, setSubmitting] = useState(false)
  const [passkeyBusy, setPasskeyBusy] = useState(false)
  // The waiting autofill request; a passkey prompt can only run when it is stopped.
  const autofill = useRef<AbortController | undefined>(undefined)
  // Opened from the admin console's "Open AgentPass login": after login an admin goes back there.
  const to: LoginTarget | undefined = params.get('to') === 'console' ? 'console' : undefined

  const info = params.has('registered')
    ? 'Account created, please log in'
    : params.has('logout')
      ? 'You have been logged out'
      : params.has('reauth')
        ? 'Please log in again to continue'
        : params.get('mfa') === 'restart'
          ? 'Too many wrong codes. Please log in again.'
          : params.get('mfa') === 'expired'
            ? 'Your sign-in expired. Please log in again.'
            : to === 'console'
              ? 'Log in to open the admin console'
              : undefined

  const goNext = useGoNext()

  useEffect(() => {
    const controller = new AbortController()
    autofill.current = controller
    void isAutofillSupported().then((supported) => {
      if (!supported || controller.signal.aborted) {
        return
      }
      signInWithPasskey({ conditional: true, signal: controller.signal, to })
        .then(({ next }) => goNext(next))
        .catch((err: unknown) => {
          // A stopped or dismissed autofill request is not an error the user caused.
          if (!controller.signal.aborted && !(err instanceof PasskeyError && err.cancelled)) {
            setError(err instanceof PasskeyError ? err.message : messageOf(err))
          }
        })
    })
    return () => controller.abort()
  }, [goNext, to])

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setError(undefined)
    setSubmitting(true)
    try {
      const { next } = await login({ email, password, ...(to !== undefined && { to }) })
      goNext(next)
    } catch (err) {
      // The server sends one message for "wrong password" and "unknown email" on purpose.
      setError(messageOf(err))
      setPassword('')
      setSubmitting(false)
    }
  }

  async function handlePasskey() {
    autofill.current?.abort()
    setError(undefined)
    setPasskeyBusy(true)
    try {
      const { next } = await signInWithPasskey({ to })
      goNext(next)
    } catch (err) {
      if (!(err instanceof PasskeyError && err.cancelled)) {
        setError(err instanceof PasskeyError ? err.message : messageOf(err))
      }
      setPasskeyBusy(false)
    }
  }

  return (
    <AuthLayout title="Welcome back" tabTitle="Log in" subtitle="Log in to your AgentPass account to continue.">
      {info !== undefined && error === undefined && <Alert tone="success">{info}</Alert>}
      {error !== undefined && <Alert tone="error">{error}</Alert>}

      <form method="post" onSubmit={handleSubmit} noValidate>
        <TextField
          id="email"
          label="Email"
          type="email"
          autoComplete="username webauthn"
          placeholder="you@example.com"
          required
          maxLength={320}
          value={email}
          onChange={setEmail}
          icon={<MailIcon />}
        />
        <TextField
          id="password"
          label="Password"
          type="password"
          autoComplete="current-password"
          placeholder="Enter your password"
          required
          maxLength={128}
          value={password}
          onChange={setPassword}
          icon={<LockIcon />}
        />
        <button type="submit" disabled={submitting || passkeyBusy}>
          {submitting && <Spinner />}
          {submitting ? 'Logging in…' : 'Log in'}
        </button>
      </form>

      {isPasskeySupported() && (
        <>
          <p className="divider">
            <span>or</span>
          </p>
          <button type="button" className="secondary" onClick={handlePasskey} disabled={submitting || passkeyBusy}>
            {passkeyBusy ? <Spinner /> : <FingerprintIcon />}
            {passkeyBusy ? 'Waiting for your passkey…' : 'Sign in with a passkey'}
          </button>
        </>
      )}

      <p className="alt">
        New to AgentPass? <Link to={ROUTES.signup}>Create an account</Link>
      </p>
    </AuthLayout>
  )
}
