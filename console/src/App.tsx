import { NavLink, Navigate, Route, Routes } from 'react-router'
import { AdminGate } from './components/AdminGate.tsx'
import AgentNew from './pages/AgentNew.tsx'
import Agents from './pages/Agents.tsx'
import AppEdit from './pages/AppEdit.tsx'
import AppNew from './pages/AppNew.tsx'
import Apps from './pages/Apps.tsx'
import Consents from './pages/Consents.tsx'
import Placeholder from './pages/Placeholder.tsx'
import Users from './pages/Users.tsx'

const pages = [
  { path: 'users', title: 'Users' },
  { path: 'apps', title: 'Apps' },
  { path: 'agents', title: 'Agents' },
  { path: 'consents', title: 'Consents' },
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
        <AdminGate>
          {(me) => (
            <Routes>
              <Route index element={<Navigate to="/users" replace />} />
              <Route path="users" element={<Users me={me} />} />
              <Route path="apps" element={<Apps />} />
              <Route path="apps/new" element={<AppNew />} />
              <Route path="apps/:id/edit" element={<AppEdit />} />
              <Route path="agents" element={<Agents />} />
              <Route path="agents/new" element={<AgentNew />} />
              <Route path="consents" element={<Consents />} />
              {pages.map(
                (p) =>
                  p.description && (
                    <Route
                      key={p.path}
                      path={p.path}
                      element={<Placeholder title={p.title} description={p.description} week={p.week} />}
                    />
                  ),
              )}
              <Route path="*" element={<Navigate to="/users" replace />} />
            </Routes>
          )}
        </AdminGate>
      </main>
    </div>
  )
}
