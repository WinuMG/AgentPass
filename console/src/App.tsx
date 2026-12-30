import type { ReactNode } from 'react'
import { Navigate, Route, Routes } from 'react-router'
import type { Permission } from './api/users.ts'
import { AdminGate } from './components/AdminGate.tsx'
import { Frame } from './components/Frame.tsx'
import { MeContext, useMay } from './lib/me.ts'
import AgentDetail from './pages/AgentDetail.tsx'
import AgentNew from './pages/AgentNew.tsx'
import Agents from './pages/Agents.tsx'
import AppEdit from './pages/AppEdit.tsx'
import AppNew from './pages/AppNew.tsx'
import Apps from './pages/Apps.tsx'
import Audit from './pages/Audit.tsx'
import Consents from './pages/Consents.tsx'
import NotAllowed from './pages/NotAllowed.tsx'
import Overview from './pages/Overview.tsx'
import Playground from './pages/Playground.tsx'
import Policies from './pages/Policies.tsx'
import PolicyForm from './pages/PolicyForm.tsx'
import Security from './pages/Security.tsx'
import Users from './pages/Users.tsx'

export default function App() {
  return (
    <AdminGate>
      {(me) => (
        <MeContext value={me}>
          <Frame>
            <Routes>
              <Route index element={<Overview />} />
              <Route path="users" element={only('users:read', <Users />)} />
              <Route path="apps" element={only('apps:read', <Apps />)} />
              <Route path="apps/new" element={only('apps:manage', <AppNew />)} />
              <Route path="apps/:id/edit" element={only('apps:manage', <AppEdit />)} />
              <Route path="agents" element={only('agents:read', <Agents />)} />
              <Route path="agents/new" element={only('agents:register', <AgentNew />)} />
              <Route path="agents/:id" element={only('agents:read', <AgentDetail />)} />
              <Route path="policies" element={only('policies:read', <Policies />)} />
              <Route path="policies/new" element={only('policies:manage', <PolicyForm />)} />
              <Route path="policies/:id" element={only('policies:manage', <PolicyForm />)} />
              <Route path="playground" element={only('policies:read', <Playground />)} />
              <Route path="consents" element={only('consents:read', <Consents />)} />
              <Route path="security" element={only('audit:read', <Security />)} />
              <Route path="audit" element={only('audit:read', <Audit />)} />
              <Route path="*" element={<Navigate to="/" replace />} />
            </Routes>
          </Frame>
        </MeContext>
      )}
    </AdminGate>
  )
}

function only(needs: Permission, page: ReactNode) {
  return <Only needs={needs}>{page}</Only>
}

/** A page whose address was typed or bookmarked by someone whose role does not allow it. */
function Only({ needs, children }: { needs: Permission; children: ReactNode }) {
  const may = useMay()
  return may(needs) ? children : <NotAllowed />
}
