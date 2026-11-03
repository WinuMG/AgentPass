import { NavLink, Navigate, Route, Routes } from 'react-router'
import Placeholder from './pages/Placeholder.tsx'

const pages = [
  { path: 'users', title: 'Users', description: 'People who can log in to AgentPass.', week: 8 },
  { path: 'apps', title: 'Apps', description: 'OAuth clients allowed to request tokens.', week: 8 },
  { path: 'agents', title: 'Agents', description: 'AI agents with an owner, allowed scopes and expiry.', week: 9 },
  { path: 'consents', title: 'Consents', description: 'What each user allowed each agent to do.', week: 11 },
  { path: 'audit', title: 'Audit log', description: 'Every login, token, agent action and approval.', week: 12 },
]

export default function App() {
  return (
    <div className="layout">
      <nav className="sidebar">
        <div className="brand">AgentPass</div>
        {pages.map((p) => (
          <NavLink key={p.path} to={`/${p.path}`}>
            {p.title}
          </NavLink>
        ))}
      </nav>
      <main className="content">
        <Routes>
          <Route index element={<Navigate to="/users" replace />} />
          {pages.map((p) => (
            <Route
              key={p.path}
              path={p.path}
              element={<Placeholder title={p.title} description={p.description} week={p.week} />}
            />
          ))}
        </Routes>
      </main>
    </div>
  )
}
