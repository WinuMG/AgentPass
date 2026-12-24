import { useSearchParams } from 'react-router'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'

// Keys are lk.agentpass.oauth.AuthorizeValidation.Reason names, and UNAVAILABLE from web.OutageAnswers. The text comes
// only from this map: nothing from the URL is ever shown, so a crafted link cannot put its own words on an AgentPass
// page.
const MESSAGES: Record<string, string> = {
  UNKNOWN_CLIENT: 'The app that sent you here is not registered with AgentPass.',
  INVALID_REDIRECT_URI:
    'The app asked us to send you back to an address it has not registered, so we stopped here to keep you safe.',
  UNAVAILABLE: 'AgentPass is not available for a moment. Go back to the app and try again shortly.',
}

const GENERIC_MESSAGE = 'This sign-in request is not valid.'

export default function OAuthErrorPage() {
  const [params] = useSearchParams()
  const reason = params.get('reason') ?? ''
  const message = Object.hasOwn(MESSAGES, reason) ? MESSAGES[reason] : GENERIC_MESSAGE

  return (
    <AuthLayout title="Sign-in stopped">
      <Alert tone="error">{message}</Alert>
      <p className="muted">You can close this page and go back to the app. If this keeps happening, contact the app.</p>
    </AuthLayout>
  )
}
