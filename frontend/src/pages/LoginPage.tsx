import { LockOutlined, UserOutlined } from '@ant-design/icons'
import { Alert, App, Button, ConfigProvider, Form, Input } from 'antd'
import zhTW from 'antd/locale/zh_TW'
import { useEffect, useState } from 'react'
import { Navigate, useLocation, useNavigate } from 'react-router-dom'
import { api, ApiError, errorMessage } from '../api'
import { useAuth } from '../auth'
import { themeFor } from '../theme'
import type { PublicMeta } from '../types'

/** 登入頁左側的放行單示意圖：條碼的線條寬度是固定的裝飾圖樣，不代表真實單號。 */
function SlipArt() {
  const bars = [3, 1, 2, 1, 1, 3, 2, 1, 3, 1, 1, 2, 3, 1, 2, 2, 1, 1, 3, 1, 2, 1, 3, 2, 1, 1, 2, 3, 1, 2, 1, 1, 3, 2]
  let x = 0
  const rects = bars.map((w, i) => {
    const r = i % 2 === 0 ? <rect key={i} x={x} y={0} width={w} height={40} /> : null
    x += w
    return r
  })
  return (
    <div className="login-slip" aria-hidden="true">
      <div className="t">出廠放行單</div>
      <div className="rows">
        <div>
          <span>攜出對象</span>
          <span>廠商　大同物流有限公司</span>
        </div>
        <div>
          <span>貨品</span>
          <span>電腦設備 3 台、辦公椅 5 張</span>
        </div>
        <div>
          <span>核准主管</span>
          <span>李建國　2026-12-29 10:02:41</span>
        </div>
      </div>
      <svg viewBox={`0 0 ${x} 40`} preserveAspectRatio="none">
        <g fill="#1b2433">{rects}</g>
      </svg>
      <div className="no">ER202612290001</div>
      <span className="stamp" data-s="APPROVED">
        已核准
      </span>
    </div>
  )
}

function LoginForm() {
  const { login, expired } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const [form] = Form.useForm<{ employeeNo: string; password: string }>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<{ tone: 'error' | 'warning'; text: string } | null>(null)
  const [meta, setMeta] = useState<PublicMeta | null>(null)

  useEffect(() => {
    api
      .get<PublicMeta>('/api/meta/public', undefined, { silentAuth: true })
      .then(setMeta)
      .catch(() => undefined)
  }, [])

  const submit = async (v: { employeeNo: string; password: string }) => {
    setBusy(true)
    setError(null)
    try {
      await login(v.employeeNo.trim(), v.password)
      const from = (location.state as { from?: string } | null)?.from
      navigate(from && from !== '/login' ? from : '/', { replace: true })
    } catch (e) {
      const locked = e instanceof ApiError && (e.code === 'ACCOUNT_LOCKED' || e.code === 'ERP_UNAVAILABLE')
      setError({ tone: locked ? 'warning' : 'error', text: errorMessage(e) })
      form.setFieldValue('password', '')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="login">
      <section className="login-art">
        <div>
          <h1>
            放行單不再手寫，
            <br />
            出廠照樣逐項查驗。
          </h1>
          <p className="lead">
            線上填單、主管簽核、警衛掃碼放行，每一步都留下工號與時間。出廠規定不變，放行單仍列印貼在貨品上。
          </p>
        </div>
        <SlipArt />
        <div className="foot">{meta?.companyName ?? ''}</div>
      </section>
      <section className="login-form">
        <h2>{meta?.systemName ?? '出廠放行單電子化作業系統'}</h2>
        <p className="sub">請使用員工 ERP 帳號登入</p>
        {expired && !error && (
          <Alert type="info" showIcon title="登入已逾時，請重新登入" style={{ marginBottom: 16 }} />
        )}
        {error && <Alert type={error.tone} showIcon title={error.text} style={{ marginBottom: 16 }} role="alert" />}
        <Form form={form} layout="vertical" onFinish={submit} requiredMark={false} size="large">
          <Form.Item
            name="employeeNo"
            label="員工帳號"
            rules={[
              { required: true, whitespace: true, message: '請輸入員工帳號' },
              { pattern: /^[A-Za-z0-9_.-]+$/, message: '員工帳號只能包含英數字' },
            ]}
          >
            <Input prefix={<UserOutlined />} autoComplete="username" autoFocus maxLength={20} />
          </Form.Item>
          <Form.Item name="password" label="密碼" rules={[{ required: true, message: '請輸入密碼' }]}>
            <Input.Password prefix={<LockOutlined />} autoComplete="current-password" maxLength={128} />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={busy} block>
            登入
          </Button>
        </Form>
        {meta && (
          <p className="rule">
            帳號與 ERP 同步，不需另外註冊。連續輸入錯誤超過 {meta.lockMaxFailures} 次，帳號將鎖定 {meta.lockHours}{' '}
            小時。
          </p>
        )}
      </section>
    </div>
  )
}

export default function LoginPage() {
  const { user, loading } = useAuth()
  if (!loading && user) {
    return <Navigate to="/" replace />
  }
  return (
    <ConfigProvider locale={zhTW} theme={themeFor('front')} button={{ autoInsertSpace: false }}>
      <App>
        <LoginForm />
      </App>
    </ConfigProvider>
  )
}
