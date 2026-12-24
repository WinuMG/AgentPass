import { Route, Routes } from 'react-router'
import AccountPage from './pages/AccountPage.tsx'
import ApproveDetailPage from './pages/ApproveDetailPage.tsx'
import ApproveInboxPage from './pages/ApproveInboxPage.tsx'
import ConnectedAgentsPage from './pages/ConnectedAgentsPage.tsx'
import ConsentPage from './pages/ConsentPage.tsx'
import LoginPage from './pages/LoginPage.tsx'
import MfaPage from './pages/MfaPage.tsx'
import NotFoundPage from './pages/NotFoundPage.tsx'
import OAuthErrorPage from './pages/OAuthErrorPage.tsx'
import SignupPage from './pages/SignupPage.tsx'
import TotpSetupPage from './pages/TotpSetupPage.tsx'
import { ROUTES } from './routes.ts'

export default function App() {
  return (
    <Routes>
      <Route path={ROUTES.login} element={<LoginPage />} />
      <Route path={ROUTES.signup} element={<SignupPage />} />
      <Route path={ROUTES.account} element={<AccountPage />} />
      <Route path={ROUTES.totpSetup} element={<TotpSetupPage />} />
      <Route path={ROUTES.connectedAgents} element={<ConnectedAgentsPage />} />
      <Route path={ROUTES.mfa} element={<MfaPage />} />
      <Route path={ROUTES.consent} element={<ConsentPage />} />
      <Route path={ROUTES.oauthError} element={<OAuthErrorPage />} />
      <Route path={ROUTES.approve} element={<ApproveInboxPage />} />
      <Route path={ROUTES.approveDetail} element={<ApproveDetailPage />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
