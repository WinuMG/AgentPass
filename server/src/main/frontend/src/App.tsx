import { Navigate, Route, Routes } from 'react-router'
import AccountPage from './pages/AccountPage.tsx'
import ConsentPage from './pages/ConsentPage.tsx'
import LoginPage from './pages/LoginPage.tsx'
import OAuthErrorPage from './pages/OAuthErrorPage.tsx'
import SignupPage from './pages/SignupPage.tsx'
import { ROUTES } from './routes.ts'

export default function App() {
  return (
    <Routes>
      <Route path={ROUTES.login} element={<LoginPage />} />
      <Route path={ROUTES.signup} element={<SignupPage />} />
      <Route path={ROUTES.account} element={<AccountPage />} />
      <Route path={ROUTES.consent} element={<ConsentPage />} />
      <Route path={ROUTES.oauthError} element={<OAuthErrorPage />} />
      <Route path="*" element={<Navigate to={ROUTES.login} replace />} />
    </Routes>
  )
}
