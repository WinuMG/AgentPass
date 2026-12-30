import { Navigate, Route, Routes } from 'react-router'
import { AdminGate } from './components/AdminGate.tsx'
import { Frame } from './components/Frame.tsx'
import AgentNew from './pages/AgentNew.tsx'
import Agents from './pages/Agents.tsx'
import AppEdit from './pages/AppEdit.tsx'
import AppNew from './pages/AppNew.tsx'
import Apps from './pages/Apps.tsx'
import Audit from './pages/Audit.tsx'
import Consents from './pages/Consents.tsx'
import Overview from './pages/Overview.tsx'
import Users from './pages/Users.tsx'

export default function App() {
  return (
    <AdminGate>
      {(me) => (
        <Frame me={me}>
          <Routes>
            <Route index element={<Overview />} />
            <Route path="users" element={<Users me={me} />} />
            <Route path="apps" element={<Apps />} />
            <Route path="apps/new" element={<AppNew />} />
            <Route path="apps/:id/edit" element={<AppEdit />} />
            <Route path="agents" element={<Agents />} />
            <Route path="agents/new" element={<AgentNew />} />
            <Route path="consents" element={<Consents />} />
            <Route path="audit" element={<Audit />} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </Frame>
      )}
    </AdminGate>
  )
}
