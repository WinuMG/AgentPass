import type { SignupInput } from '../api/auth.ts'

export type SignupFieldErrors = Partial<Record<keyof SignupInput, string>>

/** Same rules as the server (SignupRequest.java), so mistakes show at once; the server still checks everything. */
export function validateSignup({ email, password, confirmPassword }: SignupInput): SignupFieldErrors {
  const errors: SignupFieldErrors = {}
  const trimmed = email.trim()
  if (trimmed === '') {
    errors.email = 'Enter your email address'
  } else if (!/^[^\s@]+@[^\s@]+$/.test(trimmed)) {
    errors.email = 'Enter a valid email address'
  } else if (trimmed.length > 320) {
    errors.email = 'Email address is too long'
  }
  if (password.length < 12 || password.length > 128) {
    errors.password = 'Password must be 12 to 128 characters long'
  } else if (password !== confirmPassword) {
    errors.confirmPassword = 'Passwords do not match'
  }
  return errors
}
