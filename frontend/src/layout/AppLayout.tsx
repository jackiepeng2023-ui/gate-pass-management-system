import {
  AuditOutlined,
  BarChartOutlined,
  BarcodeOutlined,
  CheckSquareOutlined,
  ClockCircleOutlined,
  DownOutlined,
  FileAddOutlined,
  FileProtectOutlined,
  FormOutlined,
  HomeOutlined,
  KeyOutlined,
  LogoutOutlined,
  MenuOutlined,
  SearchOutlined,
  SettingOutlined,
  TeamOutlined,
} from '@ant-design/icons'
import { App, Button, ConfigProvider, Dropdown, Form, Input, Layout, Modal } from 'antd'
import zhTW from 'antd/locale/zh_TW'
import { useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useAuth, useMe, useMeta } from '../auth'
import { applyFieldErrors, validated } from '../components/common'
import { themeFor } from '../theme'

interface NavItem {
  to: string
  label: string
  icon: ReactNode
  show: boolean
  count?: number
  end?: boolean
}

function BrandMark() {
  return (
    <svg className="brand-mark" viewBox="0 0 34 34" aria-hidden="true">
      <rect width="34" height="34" rx="7" fill="#fff" />
      <g fill="var(--side)">
        <rect x="7" y="9" width="2.4" height="16" />
        <rect x="11" y="9" width="1.2" height="16" />
        <rect x="14" y="9" width="3.2" height="16" />
        <rect x="19" y="9" width="1.2" height="16" />
        <rect x="22" y="9" width="2.4" height="16" />
        <rect x="26" y="9" width="1.2" height="16" />
      </g>
    </svg>
  )
}

function ChangePasswordModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { message } = App.useApp()
  const [form] = Form.useForm<{ oldPassword: string; newPassword: string; confirm: string }>()
  const [busy, setBusy] = useState(false)

  const submit = async () => {
    const v = await validated(form)
    if (!v) {
      return
    }
    setBusy(true)
    try {
      await api.post('/api/auth/change-password', { oldPassword: v.oldPassword, newPassword: v.newPassword })
      message.success('密碼已變更')
      onClose()
    } catch (e) {
      if (!applyFieldErrors(form, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal
      open={open}
      title="變更密碼"
      okText="變更密碼"
      cancelText="取消"
      confirmLoading={busy}
      onOk={submit}
      onCancel={onClose}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item name="oldPassword" label="目前密碼" rules={[{ required: true, message: '請輸入目前密碼' }]}>
          <Input.Password autoComplete="current-password" />
        </Form.Item>
        <Form.Item
          name="newPassword"
          label="新密碼"
          extra="8 到 64 個字元，需同時包含英文字母與數字，且不可包含工號。"
          rules={[
            { required: true, message: '請輸入新密碼' },
            { min: 8, message: '至少 8 個字元' },
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          name="confirm"
          label="再輸入一次新密碼"
          dependencies={['newPassword']}
          rules={[
            { required: true, message: '請再輸入一次新密碼' },
            ({ getFieldValue }) => ({
              validator: (_, value) =>
                !value || value === getFieldValue('newPassword') ? Promise.resolve() : Promise.reject(new Error('兩次輸入的新密碼不一致')),
            }),
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
      </Form>
    </Modal>
  )
}

/** 後台畫面（主管簽核、出廠查驗、紙本補登、管理）使用綠色系，其餘為前台藍色系，與提案的畫面規劃一致。 */
export function areaOf(pathname: string): 'front' | 'back' {
  return /^\/(approvals|gate|paper|admin)/.test(pathname) ? 'back' : 'front'
}

export default function AppLayout() {
  const me = useMe()
  const meta = useMeta()
  const { has, badges, logout, refreshBadges } = useAuth()
  const location = useLocation()
  const navigate = useNavigate()
  const area = areaOf(location.pathname)
  const [collapsed, setCollapsed] = useState(false)
  const [narrow, setNarrow] = useState(false)
  const [passwordOpen, setPasswordOpen] = useState(false)

  useEffect(() => {
    refreshBadges()
    if (narrow) {
      setCollapsed(true)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [location.pathname])

  const isGa = has('GA', 'ADMIN')
  const front: NavItem[] = [
    { to: '/dashboard', label: '經辦工作台', icon: <HomeOutlined />, show: true },
    { to: '/permits/new', label: '新增放行單', icon: <FileAddOutlined />, show: true, end: true },
    { to: '/drafts', label: '我的草稿', icon: <FormOutlined />, show: true },
    { to: '/history', label: '歷史查詢', icon: <SearchOutlined />, show: true },
  ]
  const back: NavItem[] = [
    { to: '/approvals', label: '主管簽核', icon: <CheckSquareOutlined />, show: has('MANAGER'), count: badges.approvals },
    { to: '/gate', label: '出廠查驗', icon: <BarcodeOutlined />, show: has('GUARD'), count: badges.gate },
    { to: '/paper', label: '紙本補登', icon: <FileProtectOutlined />, show: me.canPaperBackfill || isGa },
    { to: '/admin/overview', label: '基本管理／統計', icon: <BarChartOutlined />, show: isGa },
    { to: '/admin/overdue', label: '逾期彙整', icon: <ClockCircleOutlined />, show: isGa },
    { to: '/admin/users', label: '授權管理', icon: <TeamOutlined />, show: isGa },
    { to: '/admin/audit', label: '稽核日誌', icon: <AuditOutlined />, show: isGa },
    { to: '/admin/settings', label: '系統設定', icon: <SettingOutlined />, show: has('ADMIN') },
  ].filter((n) => n.show)

  const renderNav = (items: NavItem[]) => (
    <ul className="side-nav">
      {items.map((n) => (
        <li key={n.to}>
          <NavLink to={n.to} end={n.end} className={({ isActive }) => (isActive ? 'active' : '')}>
            {n.icon}
            <span>{n.label}</span>
            {!!n.count && <span className="count" aria-label={`${n.count} 件待處理`}>{n.count}</span>}
          </NavLink>
        </li>
      ))}
    </ul>
  )

  const doLogout = async () => {
    await logout()
    navigate('/login', { replace: true })
  }

  return (
    <ConfigProvider locale={zhTW} theme={themeFor(area)} button={{ autoInsertSpace: false }}>
      <App>
        <div className="shell" data-area={area}>
          <Layout hasSider>
            <Layout.Sider
              className="side"
              width={232}
              breakpoint="lg"
              collapsedWidth={0}
              collapsed={collapsed}
              trigger={null}
              onBreakpoint={(broken) => {
                setNarrow(broken)
                setCollapsed(broken)
              }}
            >
              <NavLink to="/" className="brand">
                <BrandMark />
                <div>
                  <div className="brand-name">出廠放行單系統</div>
                  <div className="brand-co">{meta.companyName}</div>
                </div>
              </NavLink>
              <nav aria-label="主選單">
                <div className="side-group">申請作業</div>
                {renderNav(front)}
                {back.length > 0 && (
                  <>
                    <div className="side-group">簽核、查驗與管理</div>
                    {renderNav(back)}
                  </>
                )}
              </nav>
              <div className="side-foot">
                <button type="button" onClick={doLogout}>
                  <LogoutOutlined />
                  <span>登出</span>
                </button>
              </div>
            </Layout.Sider>
            <Layout>
              <header className="topbar">
                <div>
                  {narrow && (
                    <Button
                      type="text"
                      icon={<MenuOutlined />}
                      aria-label={collapsed ? '開啟選單' : '收合選單'}
                      onClick={() => setCollapsed((c) => !c)}
                    />
                  )}
                </div>
                <Dropdown
                  trigger={['click']}
                  menu={{
                    items: [
                      ...(me.passwordChangeEnabled
                        ? [{ key: 'pw', icon: <KeyOutlined />, label: '變更密碼', onClick: () => setPasswordOpen(true) }]
                        : []),
                      { key: 'out', icon: <LogoutOutlined />, label: '登出', onClick: doLogout },
                    ],
                  }}
                >
                  <button type="button" className="who" aria-label="使用者選單">
                    <span>
                      <small>
                        {me.deptName}
                        {me.managerLevelLabel ? `　${me.managerLevelLabel}` : ''}
                      </small>
                      <strong>{me.name}</strong>
                    </span>
                    <DownOutlined style={{ fontSize: 11 }} />
                  </button>
                </Dropdown>
              </header>
              <main className="content">
                <Outlet />
              </main>
            </Layout>
          </Layout>
        </div>
        <ChangePasswordModal open={passwordOpen} onClose={() => setPasswordOpen(false)} />
      </App>
    </ConfigProvider>
  )
}
