import { MailOutlined } from '@ant-design/icons'
import { Alert, App, Button, DatePicker, Modal, Select, Space, Table, Tabs } from 'antd'
import dayjs from 'dayjs'
import { useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useMeta } from '../auth'
import { PageHead, Panel, useLoad } from '../components/common'
import { addDays, dateTimeMinute, today } from '../format'
import type { DigestResult, ExpiredRow, NotificationView, Page } from '../types'

const STATUS_TEXT: Record<NotificationView['status'], string> = {
  PENDING: '等待寄送',
  SENT: '已寄出',
  FAILED: '寄送失敗',
  SKIPPED: '未寄送',
}

/**
 * 逾期彙整（FR-08）：已核准超過有效期限仍未出廠的放行單。
 * 系統每週自動彙整並分別通知相關單位主管；總務也可以在這裡指定期間，立即彙整寄送。
 */
export default function AdminOverduePage() {
  const meta = useMeta()
  const { message, modal } = App.useApp()
  const t = today()
  const [tab, setTab] = useState<'list' | 'mail'>('list')
  const [range, setRange] = useState<[string, string]>([addDays(t, -6), t])
  const [busy, setBusy] = useState(false)
  const [mailPage, setMailPage] = useState(1)
  const [mailStatus, setMailStatus] = useState<string>('')
  const [viewing, setViewing] = useState<NotificationView | null>(null)

  const overdue = useLoad(
    () => api.get<ExpiredRow[]>('/api/admin/overdue', { from: range[0], to: range[1] }),
    [range[0], range[1]],
  )
  const mails = useLoad(
    () => api.get<Page<NotificationView>>('/api/admin/notifications', { page: mailPage, size: 20, status: mailStatus }),
    [mailPage, mailStatus, tab],
  )

  const byDept = useMemo(() => {
    const m = new Map<string, number>()
    for (const r of overdue.data ?? []) {
      m.set(r.deptName, (m.get(r.deptName) ?? 0) + 1)
    }
    return Array.from(m.entries())
  }, [overdue.data])

  const resend = async (n: NotificationView) => {
    try {
      await api.post(`/api/admin/notifications/${n.id}/retry`)
      message.success(`已排入重新寄送：${n.subject}`)
      mails.reload()
    } catch (e) {
      message.error(errorMessage(e))
      mails.reload()
    }
  }

  const send = () =>
    modal.confirm({
      title: '彙整並寄送逾期通知？',
      content: (
        <>
          <p>
            期間 {range[0]} 到 {range[1]}，共 {overdue.data?.length ?? 0} 張失效的放行單。
          </p>
          <p>系統會依申請單位分別寄給該單位的一級、二級主管，另寄一份彙總給總務人員。</p>
          {!meta.mailEnabled && <p style={{ color: 'var(--st-expired)' }}>目前系統未啟用寄信功能，通知只會記錄、不會寄出。</p>}
        </>
      ),
      okText: '彙整寄送',
      cancelText: '取消',
      onOk: async () => {
        setBusy(true)
        try {
          const r = await api.post<DigestResult>('/api/admin/overdue/digest', { from: range[0], to: range[1] })
          message.success(`已彙整 ${r.permits} 張：主管通知 ${r.managerMails} 封、總務彙總 ${r.gaMails} 封，已排入寄送`)
          if (r.departmentsWithoutManager.length > 0) {
            modal.warning({
              title: '有單位查無主管，未寄出通知',
              content: `下列單位在 ERP 沒有在職的一級或二級主管：${r.departmentsWithoutManager.join('、')}`,
            })
          }
          setTab('mail')
        } catch (e) {
          message.error(errorMessage(e))
        } finally {
          setBusy(false)
        }
      },
    })

  return (
    <>
      <PageHead
        title="逾期彙整"
        desc={`放行單核准後 ${meta.validityDays} 個日曆天內未出廠即自動失效。系統每週一彙整上週失效的單，分別通知各單位主管。`}
      />
      {!meta.mailEnabled && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title="系統尚未啟用寄信功能"
          description="通知會保留在「通知紀錄」但不會寄出。請系統管理員設定郵件伺服器（SMTP）後啟用。"
        />
      )}
      <Panel flush>
        <Tabs
          activeKey={tab}
          onChange={(k) => setTab(k as 'list' | 'mail')}
          tabBarStyle={{ padding: '0 20px', marginBottom: 0 }}
          items={[
            { key: 'list', label: '逾期失效清單' },
            { key: 'mail', label: '通知紀錄' },
          ]}
        />
        {tab === 'list' ? (
          <>
            <div className="filter-row" style={{ padding: '16px 20px' }}>
              <div className="f">
                失效日期
                <DatePicker.RangePicker
                  value={[dayjs(range[0]), dayjs(range[1])]}
                  allowClear={false}
                  onChange={(v) => v?.[0] && v?.[1] && setRange([v[0].format('YYYY-MM-DD'), v[1].format('YYYY-MM-DD')])}
                  presets={[
                    { label: '近 7 天', value: [dayjs(t).subtract(6, 'day'), dayjs(t)] },
                    { label: '近 30 天', value: [dayjs(t).subtract(29, 'day'), dayjs(t)] },
                  ]}
                />
              </div>
              <div className="f" style={{ flex: 1, minWidth: 200 }}>
                &nbsp;
                <span style={{ color: 'var(--ink)', lineHeight: '36px' }}>
                  共 {overdue.data?.length ?? 0} 張
                  {byDept.length > 0 && `：${byDept.map(([d, n]) => `${d} ${n} 張`).join('、')}`}
                </span>
              </div>
              <div className="f">
                &nbsp;
                <Button type="primary" icon={<MailOutlined />} loading={busy} onClick={send}>
                  彙整並寄送通知
                </Button>
              </div>
            </div>
            <Table<ExpiredRow>
              rowKey="id"
              loading={overdue.loading}
              dataSource={overdue.data ?? []}
              pagination={{ pageSize: 20, hideOnSinglePage: true }}
              scroll={{ x: 1000 }}
              locale={{
                emptyText: (
                  <div className="empty-note">
                    <strong>這段期間沒有逾期失效的放行單</strong>
                  </div>
                ),
              }}
              columns={[
                {
                  title: '單號',
                  dataIndex: 'permitNo',
                  width: 170,
                  render: (no: string, r) => (
                    <Link className="permit-no" to={`/permits/${r.id}`}>
                      {no}
                    </Link>
                  ),
                },
                { title: '申請單位', dataIndex: 'deptName', width: 100 },
                { title: '申請人', dataIndex: 'applicantName', width: 90 },
                { title: '攜出對象', dataIndex: 'recipientName', ellipsis: true },
                { title: '貨品', dataIndex: 'items', ellipsis: true },
                { title: '核准主管', dataIndex: 'approverName', width: 96 },
                { title: '核准時間', dataIndex: 'approvedAt', className: 'num nowrap', width: 150, render: dateTimeMinute },
                { title: '失效時間', dataIndex: 'expiresAt', className: 'num nowrap', width: 150, render: dateTimeMinute },
              ]}
            />
          </>
        ) : (
          <>
            <div className="filter-row" style={{ padding: '16px 20px' }}>
              <div className="f">
                寄送狀態
                <Select
                  style={{ width: 150 }}
                  value={mailStatus}
                  onChange={(v) => {
                    setMailStatus(v)
                    setMailPage(1)
                  }}
                  options={[
                    { value: '', label: '全部' },
                    { value: 'SENT', label: '已寄出' },
                    { value: 'PENDING', label: '等待寄送' },
                    { value: 'FAILED', label: '寄送失敗' },
                    { value: 'SKIPPED', label: '未寄送' },
                  ]}
                />
              </div>
              <div className="f">
                &nbsp;
                <Button onClick={mails.reload}>重新整理</Button>
              </div>
            </div>
            <Table<NotificationView>
              rowKey="id"
              loading={mails.loading}
              dataSource={mails.data?.items ?? []}
              scroll={{ x: 1000 }}
              pagination={{
                current: mailPage,
                pageSize: 20,
                total: mails.data?.total ?? 0,
                onChange: setMailPage,
                hideOnSinglePage: true,
                showTotal: (n) => `共 ${n} 筆`,
              }}
              locale={{ emptyText: <div className="empty-note">沒有通知紀錄</div> }}
              columns={[
                { title: '建立時間', dataIndex: 'createdAt', className: 'num nowrap', width: 150, render: dateTimeMinute },
                { title: '類型', dataIndex: 'typeLabel', width: 170 },
                {
                  title: '收件人',
                  key: 'to',
                  width: 200,
                  render: (_, n) => (
                    <>
                      {n.recipientName}
                      <div className="muted" style={{ fontSize: 12.5 }}>
                        {n.recipientEmail ?? '沒有電子郵件'}
                      </div>
                    </>
                  ),
                },
                { title: '主旨', dataIndex: 'subject', ellipsis: true },
                {
                  title: '狀態',
                  dataIndex: 'status',
                  width: 200,
                  render: (s: NotificationView['status'], n) => (
                    <>
                      {STATUS_TEXT[s]}
                      {n.sentAt && <span className="muted num">　{dateTimeMinute(n.sentAt)}</span>}
                      {n.error && (
                        <div className="muted" style={{ fontSize: 12.5 }}>
                          {n.error}
                        </div>
                      )}
                    </>
                  ),
                },
                {
                  title: '操作',
                  key: 'op',
                  width: 150,
                  render: (_, n) => (
                    <Space size={12}>
                      <Button type="link" style={{ padding: 0 }} onClick={() => setViewing(n)}>
                        看內容
                      </Button>
                      {meta.mailEnabled && (n.status === 'FAILED' || n.status === 'SKIPPED') && (
                        <Button type="link" style={{ padding: 0 }} onClick={() => resend(n)}>
                          重新寄送
                        </Button>
                      )}
                    </Space>
                  ),
                },
              ]}
            />
          </>
        )}
      </Panel>

      <Modal open={!!viewing} title={viewing?.subject} footer={null} onCancel={() => setViewing(null)} width={680}>
        <p className="muted">
          收件人：{viewing?.recipientName}　{viewing?.recipientEmail ?? '沒有電子郵件'}
        </p>
        <pre className="mail-body">{viewing?.body}</pre>
      </Modal>
    </>
  )
}
