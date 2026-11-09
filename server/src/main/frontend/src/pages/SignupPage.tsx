import { useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { signup, type SignupInput } from '../api/auth.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { TextField } from '../components/TextField.tsx'
import { ROUTES } from '../routes.ts'
import { validateSignup, type SignupFieldErrors as FieldErrors } from './signupValidation.ts'

export default function SignupPage() {
  const navigate = useNavigate()
  const [form, setForm] = useState<SignupInput>({ email: '', password: '', confirmPassword: '' })
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({})
  const [error, setError] = useState<string>()
  const [submitting, setSubmitting] = useState(false)

  const update = (field: keyof SignupInput) => (value: string) => setForm((current) => ({ ...current, [field]: value }))

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setError(undefined)
    const errors = validateSignup(form)
    setFieldErrors(errors)
    if (Object.keys(errors).length > 0) {
      return
    }
    setSubmitting(true)
    try {
      await signup(form)
      navigate(`${ROUTES.login}?registered`, { replace: true })
    } catch (err) {
      if (err instanceof ApiError && err.code === 'validation_failed' && err.problem.errors !== undefined) {
        setFieldErrors(err.problem.errors as FieldErrors)
      } else if (err instanceof ApiError && err.code === 'email_taken') {
        setFieldErrors({ email: err.message })
      } else {
        setError(messageOf(err))
      }
      setSubmitting(false)
    }
  }

  return (
    <AuthLayout title="Create your account">
      {error !== undefined && <Alert tone="error">{error}</Alert>}

      <form method="post" onSubmit={handleSubmit} noValidate>
        <TextField
          id="email"
          label="Email"
          type="email"
          autoComplete="email"
          required
          maxLength={320}
          value={form.email}
          onChange={update('email')}
          error={fieldErrors.email}
        />
        <TextField
          id="password"
          label="Password"
          type="password"
          autoComplete="new-password"
          required
          minLength={12}
          maxLength={128}
          value={form.password}
          onChange={update('password')}
          hint="At least 12 characters."
          error={fieldErrors.password}
        />
        <TextField
          id="confirmPassword"
          label="Confirm password"
          type="password"
          autoComplete="new-password"
          required
          maxLength={128}
          value={form.confirmPassword}
          onChange={update('confirmPassword')}
          error={fieldErrors.confirmPassword}
        />
        <button type="submit" disabled={submitting}>
          {submitting ? 'Creating account…' : 'Create account'}
        </button>
      </form>

      <p className="alt">
        Already have an account? <Link to={ROUTES.login}>Log in</Link>
      </p>
    </AuthLayout>
  )
}
