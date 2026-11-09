import { useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { login } from '../api/auth.ts'
import { messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { TextField } from '../components/TextField.tsx'
import { goToServerPage } from '../navigation.ts'
import { ROUTES, isAppRoute, isSafeNext } from '../routes.ts'

export default function LoginPage() {
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<string>()
  const [submitting, setSubmitting] = useState(false)

  const info = params.has('registered')
    ? 'Account created, please log in'
    : params.has('logout')
      ? 'You have been logged out'
      : undefined

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setError(undefined)
    setSubmitting(true)
    try {
      const { next } = await login({ email, password })
      const destination = isSafeNext(next) ? next : ROUTES.account
      if (isAppRoute(destination)) {
        navigate(destination, { replace: true })
      } else {
        // A server page (back to /authorize), so load it from the server.
        goToServerPage(destination)
      }
    } catch (err) {
      // The server sends one message for "wrong password" and "unknown email" on purpose.
      setError(messageOf(err))
      setPassword('')
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout title="Log in">
      {info !== undefined && error === undefined && <Alert tone="success">{info}</Alert>}
      {error !== undefined && <Alert tone="error">{error}</Alert>}

      <form method="post" onSubmit={handleSubmit} noValidate>
        <TextField
          id="email"
          label="Email"
          type="email"
          autoComplete="email"
          required
          maxLength={320}
          value={email}
          onChange={setEmail}
        />
        <TextField
          id="password"
          label="Password"
          type="password"
          autoComplete="current-password"
          required
          maxLength={128}
          value={password}
          onChange={setPassword}
        />
        <button type="submit" disabled={submitting}>
          {submitting ? 'Logging in…' : 'Log in'}
        </button>
      </form>

      <p className="alt">
        New to AgentPass? <Link to={ROUTES.signup}>Create an account</Link>
      </p>
    </AuthLayout>
  )
}
