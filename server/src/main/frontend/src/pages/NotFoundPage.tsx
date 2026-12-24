import { Link } from 'react-router'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { ROUTES } from '../routes.ts'

/** Every address the app does not know; the server also shows it when a page fails (web.ErrorPage). */
export default function NotFoundPage() {
  return (
    <AuthLayout title="This page is not available">
      <p>The address may be mistyped, or the link is old. If an app sent you here, go back to it and try again.</p>
      <p>
        <Link to={ROUTES.account}>Go to your account</Link>
      </p>
    </AuthLayout>
  )
}
