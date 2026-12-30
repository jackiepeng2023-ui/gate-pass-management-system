import { PlusOutlined, SyncOutlined } from '@ant-design/icons'
import { Alert, App, Button, Checkbox, Form, Input, Modal, Select, Space, Switch, Table, Typography } from 'antd'
import { useEffect, useState } from 'react'
import { api, errorMessage } from '../api'
import { useAuth, useMe, useMeta } from '../auth'
import { applyFieldErrors, PageHead, Panel, useLoad, validated } from '../components/common'
import { dateTimeMinute } from '../format'
import type { Department, UserView } from '../types'

const ROLE_LABEL: Record<string, string> = { GUARD: '警衛', GA: '總務', ADMIN: '系統管理員' }

interface EmployeeForm {
  empNo: string
  name: string
  email?: string
  deptCode: string
  title?: string
  managerLevel: number
  active: boolean
}

/**
 * 授權管理。
 * 人員、單位與主管層級來自 ERP（或內建員工目錄）；這裡只管理本系統的角色：警衛、總務、系統管理員，以及紙本補登授權。
 * 調整後下一個操作立即生效，並留下稽核紀錄。
 */
export default function AdminUsersPage() {
  const me = useMe()
  const meta = useMeta()
  const { has } = useAuth()
  const { message, modal } = App.useApp()
  const isAdmin = has('ADMIN')
  const canMaintain = isAdmin && meta.directoryManaged
  const [keyword, setKeyword] = useState('')
  const users = useLoad(() => api.get<UserView[]>('/api/admin/users', { keyword }), [keyword])
  const [access, setAccess] = useState<UserView | null>(null)
  const [accessForm] = Form.useForm<{ roles: string[]; canPaperBackfill: boolean }>()
  const [employee, setEmployee] = useState<{ mode: 'new' | 'edit'; user?: UserView } | null>(null)
  const [employeeForm] = Form.useForm<EmployeeForm>()
  const [departments, setDepartments] = useState<Department[]>([])
  const [deptOpen, setDeptOpen] = useState(false)
  const [deptForm] = Form.useForm<{ code: string; name: string }>()
  const [busy, setBusy] = useState(false)

  const loadDepartments = () => {
    if (canMaintain) {
      api
        .get<Department[]>('/api/admin/directory/departments')
        .then(setDepartments)
        .catch(() => undefined)
    }
  }
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(loadDepartments, [canMaintain])

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setBusy(true)
    try {
      await fn()
      message.success(ok)
      users.reload()
      return true
    } catch (e) {
      message.error(errorMessage(e))
      return false
    } finally {
      setBusy(false)
    }
  }

  const showPassword = (title: string, empNo: string, password: string) =>
    modal.info({
      title,
      width: 480,
      content: (
        <>
          <p>
            工號 <strong>{empNo}</strong> 的初始密碼如下。這是唯一一次顯示，請立即轉交本人，並請對方登入後變更密碼。
          </p>
          <Typography.Paragraph copyable={{ text: password }} style={{ fontSize: 20, letterSpacing: '0.08em' }}>
            <code>{password}</code>
          </Typography.Paragraph>
        </>
      ),
      okText: '我已記下',
    })

  const openAccess = (u: UserView) => {
    accessForm.setFieldsValue({ roles: u.roles, canPaperBackfill: u.canPaperBackfill })
    setAccess(u)
  }

  const saveAccess = async () => {
    if (!access) {
      return
    }
    const v = accessForm.getFieldsValue()
    const ok = await run(
      () => api.put(`/api/admin/users/${access.empNo}/access`, { roles: v.roles ?? [], canPaperBackfill: !!v.canPaperBackfill }),
      `已更新 ${access.name} 的授權`,
    )
    if (ok) {
      setAccess(null)
    }
  }

  const openEmployee = (mode: 'new' | 'edit', user?: UserView) => {
    employeeForm.resetFields()
    if (user) {
      employeeForm.setFieldsValue({
        empNo: user.empNo,
        name: user.name,
        email: user.email ?? '',
        deptCode: user.deptCode ?? undefined,
        title: user.title ?? '',
        managerLevel: user.managerLevel,
        active: user.active,
      })
    } else {
      employeeForm.setFieldsValue({ managerLevel: 0, active: true })
    }
    setEmployee({ mode, user })
  }

  const saveEmployee = async () => {
    if (!employee) {
      return
    }
    const v = await validated(employeeForm)
    if (!v) {
      return
    }
    setBusy(true)
    try {
      if (employee.mode === 'new') {
        const res = await api.post<{ initialPassword: string }>('/api/admin/directory/employees', v)
        setEmployee(null)
        users.reload()
        showPassword('人員已新增', v.empNo, res.initialPassword)
      } else {
        await api.put(`/api/admin/directory/employees/${v.empNo}`, v)
        setEmployee(null)
        users.reload()
        message.success(`已更新 ${v.name} 的資料`)
      }
    } catch (e) {
      if (!applyFieldErrors(employeeForm, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  const resetPassword = (u: UserView) =>
    modal.confirm({
      title: `重設 ${u.name}（${u.empNo}）的密碼？`,
      content: '系統會產生一組新的初始密碼並解除鎖定，原密碼立即失效。',
      okText: '重設密碼',
      cancelText: '取消',
      onOk: async () => {
        try {
          const res = await api.post<{ initialPassword: string }>(`/api/admin/directory/employees/${u.empNo}/reset-password`)
          users.reload()
          showPassword('密碼已重設', u.empNo, res.initialPassword)
        } catch (e) {
          message.error(errorMessage(e))
        }
      },
    })

  const saveDepartment = async () => {
    const v = await validated(deptForm)
    if (!v) {
      return
    }
    setBusy(true)
    try {
      await api.post('/api/admin/directory/departments', { code: v.code.trim(), name: v.name.trim(), active: true })
      message.success(`已新增單位 ${v.name}`)
      setDeptOpen(false)
      loadDepartments()
    } catch (e) {
      if (!applyFieldErrors(deptForm, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <PageHead
        title="授權管理"
        desc={`帳號來源：${meta.accountSource}。人員、單位與主管層級與來源同步；本頁管理本系統的角色與紙本補登授權。`}
        extra={
          <Space wrap>
            {canMaintain && (
              <>
                <Button onClick={() => { deptForm.resetFields(); setDeptOpen(true) }}>新增單位</Button>
                <Button icon={<PlusOutlined />} onClick={() => openEmployee('new')}>
                  新增人員
                </Button>
              </>
            )}
            <Button
              icon={<SyncOutlined />}
              loading={busy}
              onClick={() => run(() => api.post('/api/admin/users/sync'), '已與帳號來源同步人員資料')}
            >
              立即同步
            </Button>
          </Space>
        }
      />
      {!meta.directoryManaged && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          title="人員與單位由企業 ERP 管理"
          description="新增、停用人員或調整主管層級請在 ERP 進行，完成後按「立即同步」。系統每天也會自動同步一次。"
        />
      )}
      <Panel
        extra={
          <Input.Search
            style={{ width: 280 }}
            allowClear
            placeholder="工號、姓名或單位"
            onSearch={(v) => setKeyword(v.trim())}
          />
        }
        title={`人員　${users.data?.length ?? 0} 人`}
        flush
      >
        <Table<UserView>
          rowKey="empNo"
          loading={users.loading}
          dataSource={users.data ?? []}
          pagination={{ pageSize: 50, hideOnSinglePage: true }}
          scroll={{ x: 1080 }}
          columns={[
            { title: '工號', dataIndex: 'empNo', className: 'num', width: 90 },
            {
              title: '姓名',
              key: 'name',
              width: 150,
              render: (_, u) => (
                <>
                  <strong>{u.name}</strong>
                  <div className="muted" style={{ fontSize: 12.5 }}>
                    {u.title}
                  </div>
                </>
              ),
            },
            {
              title: '單位／主管層級',
              key: 'dept',
              width: 130,
              render: (_, u) => (
                <>
                  {u.deptName}
                  <div className="muted" style={{ fontSize: 12.5 }}>
                    {u.managerLevelLabel || '非主管'}
                  </div>
                </>
              ),
            },
            {
              title: '本系統角色',
              key: 'roles',
              render: (_, u) => {
                const list = [...u.roles.map((r) => ROLE_LABEL[r]), ...(u.canPaperBackfill ? ['紙本補登'] : [])]
                return list.length > 0 ? list.join('、') : <span className="muted">一般使用者</span>
              },
            },
            {
              title: '狀態',
              key: 'state',
              width: 170,
              render: (_, u) =>
                !u.active ? (
                  <span className="status" data-s="CANCELLED">
                    已停用
                  </span>
                ) : u.lockedUntil ? (
                  <span className="status" data-s="EXPIRED">
                    鎖定至 {dateTimeMinute(u.lockedUntil).slice(5)}
                  </span>
                ) : (
                  <span className="status" data-s="APPROVED">
                    使用中
                  </span>
                ),
            },
            {
              title: '最近登入',
              dataIndex: 'lastLoginAt',
              className: 'num nowrap',
              width: 150,
              render: (v: string | null) => (v ? dateTimeMinute(v) : <span className="muted">尚未登入</span>),
            },
            {
              title: '操作',
              key: 'op',
              width: 250,
              fixed: 'right',
              render: (_, u) => (
                <Space size={4} wrap>
                  <Button size="small" onClick={() => openAccess(u)}>
                    設定授權
                  </Button>
                  {u.lockedUntil && (
                    <Button
                      size="small"
                      onClick={() => run(() => api.post(`/api/admin/users/${u.empNo}/unlock`), `已解除 ${u.name} 的鎖定`)}
                    >
                      解除鎖定
                    </Button>
                  )}
                  {canMaintain && (
                    <>
                      <Button size="small" type="text" onClick={() => openEmployee('edit', u)}>
                        編輯
                      </Button>
                      <Button size="small" type="text" onClick={() => resetPassword(u)}>
                        重設密碼
                      </Button>
                    </>
                  )}
                </Space>
              ),
            },
          ]}
        />
      </Panel>

      <Modal
        open={!!access}
        title={`設定授權：${access?.name ?? ''}（${access?.empNo ?? ''}）`}
        okText="儲存"
        cancelText="取消"
        confirmLoading={busy}
        onOk={saveAccess}
        onCancel={() => setAccess(null)}
        destroyOnHidden
      >
        <p className="muted" style={{ marginTop: 0 }}>
          每位員工都可以申請放行單；{access?.managerLevelLabel ? `此人為${access.managerLevelLabel}，可簽核本單位的申請。` : '主管身分由 ERP 的主管層級決定。'}
        </p>
        <Form form={accessForm} layout="vertical">
          <Form.Item name="roles" label="本系統角色">
            <Checkbox.Group>
              <Space orientation="vertical">
                <Checkbox value="GUARD">警衛（出廠查驗、確認出廠、退回）</Checkbox>
                <Checkbox value="GA">總務（統計、全部單據查詢、逾期彙整、授權管理）</Checkbox>
                <Checkbox value="ADMIN" disabled={!isAdmin || access?.empNo === me.empNo}>
                  系統管理員（系統設定、員工目錄；只有系統管理員可以指派）
                </Checkbox>
              </Space>
            </Checkbox.Group>
          </Form.Item>
          <Form.Item name="canPaperBackfill" valuePropName="checked" style={{ marginBottom: 0 }}>
            <Checkbox>紙本補登授權（系統異常期間的紙本放行單，可由此人補登）</Checkbox>
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={!!employee}
        title={employee?.mode === 'new' ? '新增人員' : `編輯人員：${employee?.user?.name ?? ''}`}
        okText={employee?.mode === 'new' ? '新增並產生初始密碼' : '儲存'}
        cancelText="取消"
        confirmLoading={busy}
        onOk={saveEmployee}
        onCancel={() => setEmployee(null)}
        destroyOnHidden
      >
        <Form form={employeeForm} layout="vertical">
          <Form.Item
            name="empNo"
            label="工號"
            rules={[
              { required: true, whitespace: true, message: '請填寫工號' },
              { pattern: /^[A-Za-z0-9_.-]+$/, message: '工號只能包含英數字' },
              { max: 20, message: '最多 20 個字元' },
            ]}
          >
            <Input disabled={employee?.mode === 'edit'} maxLength={20} />
          </Form.Item>
          <Form.Item name="name" label="姓名" rules={[{ required: true, whitespace: true, message: '請填寫姓名' }]}>
            <Input maxLength={100} />
          </Form.Item>
          <Form.Item
            name="email"
            label="電子郵件"
            extra="用來接收待簽核、核准、退回與逾期通知。"
            rules={[{ type: 'email', message: '電子郵件格式不正確' }]}
          >
            <Input maxLength={254} />
          </Form.Item>
          <Form.Item name="deptCode" label="單位" rules={[{ required: true, message: '請選擇單位' }]}>
            <Select options={departments.map((d) => ({ value: d.code, label: `${d.name}（${d.code}）` }))} placeholder="請選擇" />
          </Form.Item>
          <Form.Item name="title" label="職稱">
            <Input maxLength={100} />
          </Form.Item>
          <Form.Item name="managerLevel" label="主管層級" extra="一級、二級主管可被本單位的經辦指定為核准人。">
            <Select
              options={[
                { value: 0, label: '非主管' },
                { value: 2, label: '二級主管' },
                { value: 1, label: '一級主管' },
              ]}
            />
          </Form.Item>
          <Form.Item name="active" label="在職" valuePropName="checked" extra="停用後立即無法登入，已登入的工作階段也會失效；歷史單據保留。">
            <Switch disabled={employee?.user?.empNo === me.empNo} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={deptOpen}
        title="新增單位"
        okText="新增"
        cancelText="取消"
        confirmLoading={busy}
        onOk={saveDepartment}
        onCancel={() => setDeptOpen(false)}
        destroyOnHidden
      >
        <Form form={deptForm} layout="vertical">
          <Form.Item
            name="code"
            label="單位代碼"
            rules={[
              { required: true, whitespace: true, message: '請填寫單位代碼' },
              { pattern: /^[A-Za-z0-9_-]+$/, message: '只能包含英數字' },
            ]}
          >
            <Input maxLength={20} placeholder="例如：D500" />
          </Form.Item>
          <Form.Item name="name" label="單位名稱" rules={[{ required: true, whitespace: true, message: '請填寫單位名稱' }]}>
            <Input maxLength={100} placeholder="例如：品保部" />
          </Form.Item>
        </Form>
      </Modal>
    </>
  )
}
