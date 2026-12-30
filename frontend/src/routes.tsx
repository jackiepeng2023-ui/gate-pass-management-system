import { Spin } from 'antd'
import type { ReactNode } from 'react'
import { Navigate, Route, Routes, useLocation } from 'react-router-dom'
import { useAuth } from './auth'
import AppLayout from './layout/AppLayout'
import AdminAuditPage from './pages/AdminAuditPage'
import AdminOverduePage from './pages/AdminOverduePage'
import AdminOverviewPage from './pages/AdminOverviewPage'
import AdminSettingsPage from './pages/AdminSettingsPage'
import AdminUsersPage from './pages/AdminUsersPage'
import ApprovalsPage from './pages/ApprovalsPage'
import DashboardPage from './pages/DashboardPage'
import DraftsPage from './pages/DraftsPage'
import GatePage from './pages/GatePage'
import HistoryPage from './pages/HistoryPage'
import LoginPage from './pages/LoginPage'
import PaperPage from './pages/PaperPage'
import PermitDetailPage from './pages/PermitDetailPage'
import PermitEditPage from './pages/PermitEditPage'
import type { Role } from './types'

function RequireAuth({ children }: { children: ReactNode }) {
  const { user, loading } = useAuth()
  const location = useLocation()
  if (loading) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100vh' }}>
        <Spin size="large" />
      </div>
    )
  }
  if (!user) {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />
  }
  return children
}

/** 沒有該角色的人即使直接輸入網址也看不到畫面；後端另有相同的權限檢查。 */
function RequireRole({ roles, paper, children }: { roles: Role[]; paper?: boolean; children: ReactNode }) {
  const { user, has } = useAuth()
  if (has(...roles) || (paper && user?.canPaperBackfill)) {
    return children
  }
  return (
    <div className="panel">
      <div className="empty-note">
        <strong>您沒有使用這個功能的權限</strong>
        如需使用，請洽總務單位在「授權管理」開通。
      </div>
    </div>
  )
}

/** 登入後的第一個畫面：警衛直接進查驗、只負責簽核的主管進簽核，其他人進工作台。 */
function Home() {
  const { has } = useAuth()
  if (has('GUARD') && !has('MANAGER', 'GA', 'ADMIN')) {
    return <Navigate to="/gate" replace />
  }
  return <Navigate to="/dashboard" replace />
}

export default function AppRoutes() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route
        element={
          <RequireAuth>
            <AppLayout />
          </RequireAuth>
        }
      >
        <Route index element={<Home />} />
        <Route path="/dashboard" element={<DashboardPage />} />
        <Route path="/permits/new" element={<PermitEditPage />} />
        <Route path="/permits/:id" element={<PermitDetailPage />} />
        <Route path="/permits/:id/edit" element={<PermitEditPage />} />
        <Route path="/drafts" element={<DraftsPage />} />
        <Route path="/history" element={<HistoryPage />} />
        <Route
          path="/approvals"
          element={
            <RequireRole roles={['MANAGER']}>
              <ApprovalsPage />
            </RequireRole>
          }
        />
        <Route
          path="/gate"
          element={
            <RequireRole roles={['GUARD']}>
              <GatePage />
            </RequireRole>
          }
        />
        <Route
          path="/paper"
          element={
            <RequireRole roles={['GA', 'ADMIN']} paper>
              <PaperPage />
            </RequireRole>
          }
        />
        <Route
          path="/paper/:id/edit"
          element={
            <RequireRole roles={['GA', 'ADMIN']} paper>
              <PaperPage />
            </RequireRole>
          }
        />
        <Route
          path="/admin/overview"
          element={
            <RequireRole roles={['GA', 'ADMIN']}>
              <AdminOverviewPage />
            </RequireRole>
          }
        />
        <Route
          path="/admin/overdue"
          element={
            <RequireRole roles={['GA', 'ADMIN']}>
              <AdminOverduePage />
            </RequireRole>
          }
        />
        <Route
          path="/admin/users"
          element={
            <RequireRole roles={['GA', 'ADMIN']}>
              <AdminUsersPage />
            </RequireRole>
          }
        />
        <Route
          path="/admin/audit"
          element={
            <RequireRole roles={['GA', 'ADMIN']}>
              <AdminAuditPage />
            </RequireRole>
          }
        />
        <Route
          path="/admin/settings"
          element={
            <RequireRole roles={['ADMIN']}>
              <AdminSettingsPage />
            </RequireRole>
          }
        />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}
