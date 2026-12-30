import { SafetyCertificateOutlined } from '@ant-design/icons'
import { Alert, App, Button, DatePicker, Input, Select, Table, Tabs } from 'antd'
import dayjs from 'dayjs'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useAuth } from '../auth'
import { PageHead, Panel, useLoad } from '../components/common'
import { dateTime } from '../format'
import type { AuditEvent, Page, VerifyResult } from '../types'

const ACTIONS: [string, string][] = [
  ['SUBMITTED', '送出申請'],
  ['RESUBMITTED', '修改後重新送審'],
  ['REASSIGNED', '改派核准人'],
  ['APPROVED', '主管核准'],
  ['MANAGER_RETURNED', '主管退回'],
  ['GUARD_RETURNED', '警衛退回'],
  ['EXIT_CONFIRMED', '警衛確認出廠'],
  ['WITHDRAWN', '經辦撤回'],
  ['VOIDED', '經辦作廢'],
  ['EXPIRED', '逾期失效'],
  ['PAPER_SUBMITTED', '紙本補登送審'],
  ['PAPER_RESUBMITTED', '紙本補登重新送審'],
  ['PAPER_APPROVED', '紙本補登核准留存'],
  ['PDF_GENERATED', '產生放行單 PDF'],
  ['ACCESS_CHANGED', '調整使用者授權'],
  ['USER_UNLOCKED', '解除帳號鎖定'],
  ['SETTINGS_CHANGED', '修改系統設定'],
  ['DIGEST_SENT', '逾期彙整通知'],
  ['ERP_SYNCED', '同步 ERP 人員資料'],
  ['DIRECTORY_CHANGED', '維護員工目錄'],
  ['PASSWORD_RESET', '重設密碼'],
  ['PASSWORD_CHANGED', '變更密碼'],
]

interface LoginEvent {
  loginId: string
  success: boolean
  outcome: string
  clientIp: string | null
  occurredAt: string
}

const LOGIN_OUTCOME: Record<string, string> = {
  OK: '登入成功',
  INVALID_CREDENTIALS: '帳號或密碼錯誤',
  LOCKED: '帳號鎖定中',
  DISABLED: '帳號已停用',
  ERP_UNAVAILABLE: '帳號驗證服務（ERP）無法連線',
  RATE_LIMITED: '嘗試次數過多，暫時拒絕',
}

/** 登入紀錄（限系統管理員）：最近 200 次登入嘗試，含失敗與被鎖定的嘗試。 */
function LoginEvents() {
  const { data, loading } = useLoad(() => api.get<LoginEvent[]>('/api/admin/login-events'), [])
  return (
    <Table<LoginEvent>
      rowKey={(r) => `${r.occurredAt}-${r.loginId}-${r.outcome}`}
      size="small"
      loading={loading}
      dataSource={data ?? []}
      pagination={{ pageSize: 50, hideOnSinglePage: true, showTotal: (n) => `最近 ${n} 次` }}
      locale={{ emptyText: <div className="empty-note">沒有登入紀錄</div> }}
      columns={[
        { title: '時間', dataIndex: 'occurredAt', className: 'num nowrap', width: 190, render: dateTime },
        { title: '輸入的帳號', dataIndex: 'loginId', className: 'num', width: 160 },
        {
          title: '結果',
          dataIndex: 'outcome',
          render: (o: string, r) => (
            <span className="status" data-s={r.success ? 'APPROVED' : o === 'LOCKED' ? 'EXPIRED' : 'RETURNED'}>
              {LOGIN_OUTCOME[o] ?? o}
            </span>
          ),
        },
        { title: '來源 IP', dataIndex: 'clientIp', className: 'num', width: 200, render: (v: string | null) => v ?? '—' },
      ]}
    />
  )
}

/**
 * 稽核日誌（FR-09）：所有簽核與管理動作的紀錄，唯讀。
 * 「驗證完整性」會從第一筆逐筆重算雜湊，確認沒有紀錄被修改、刪除或插入。
 */
export default function AdminAuditPage() {
  const { message } = App.useApp()
  const { has } = useAuth()
  const [tab, setTab] = useState<'audit' | 'login'>('audit')
  const [filters, setFilters] = useState({ permitNo: '', actor: '', action: '', from: '', to: '' })
  const [page, setPage] = useState(1)
  const [verify, setVerify] = useState<VerifyResult | null>(null)
  const [verifying, setVerifying] = useState(false)
  const key = JSON.stringify(filters)
  const { data, loading } = useLoad(
    () => api.get<Page<AuditEvent>>('/api/admin/audit', { ...filters, page, size: 50 }),
    [key, page],
  )

  const change = (c: Partial<typeof filters>) => {
    setFilters((f) => ({ ...f, ...c }))
    setPage(1)
  }

  const runVerify = async () => {
    setVerifying(true)
    try {
      setVerify(await api.get<VerifyResult>('/api/admin/audit/verify'))
    } catch (e) {
      message.error(errorMessage(e))
    } finally {
      setVerifying(false)
    }
  }

  return (
    <>
      <PageHead
        title="稽核日誌"
        desc="每個動作都記錄工號、姓名、身分、動作與伺服器時間（精確到秒）。紀錄只能新增，不能修改或刪除。"
        extra={
          <Button icon={<SafetyCertificateOutlined />} loading={verifying} onClick={runVerify}>
            驗證完整性
          </Button>
        }
      />
      {verify && (
        <Alert
          type={verify.ok ? 'success' : 'error'}
          showIcon
          closable
          onClose={() => setVerify(null)}
          style={{ marginBottom: 16 }}
          title={verify.ok ? '稽核日誌完整，未發現竄改' : '稽核日誌驗證失敗'}
          description={`${verify.message}（驗證時間 ${dateTime(verify.verifiedAt)}）`}
        />
      )}
      {has('ADMIN') && (
        <Tabs
          activeKey={tab}
          onChange={(k) => setTab(k as 'audit' | 'login')}
          items={[
            { key: 'audit', label: '操作紀錄' },
            { key: 'login', label: '登入紀錄' },
          ]}
        />
      )}
      {tab === 'login' ? (
        <Panel title="登入紀錄" hint="最近 200 次登入嘗試。系統不記錄輸入的密碼。" flush>
          <LoginEvents />
        </Panel>
      ) : (
        <>
      <Panel>
        <div className="filter-row">
          <div className="f">
            日期
            <DatePicker.RangePicker
              value={[filters.from ? dayjs(filters.from) : null, filters.to ? dayjs(filters.to) : null]}
              allowEmpty={[true, true]}
              onChange={(v) => change({ from: v?.[0]?.format('YYYY-MM-DD') ?? '', to: v?.[1]?.format('YYYY-MM-DD') ?? '' })}
            />
          </div>
          <div className="f">
            動作
            <Select
              style={{ width: 200 }}
              allowClear
              showSearch={{ optionFilterProp: 'label' }}
              placeholder="全部"
              value={filters.action || undefined}
              onChange={(v) => change({ action: v ?? '' })}
              options={ACTIONS.map(([value, label]) => ({ value, label }))}
            />
          </div>
          <div className="f">
            單號
            <Input.Search style={{ width: 190 }} allowClear placeholder="放行單單號" onSearch={(v) => change({ permitNo: v.trim() })} />
          </div>
          <div className="f">
            人員
            <Input.Search style={{ width: 170 }} allowClear placeholder="工號或姓名" onSearch={(v) => change({ actor: v.trim() })} />
          </div>
        </div>
      </Panel>
      <Panel title={`紀錄　${data?.total ?? 0} 筆`} flush>
        <Table<AuditEvent>
          rowKey="id"
          size="small"
          loading={loading}
          dataSource={data?.items ?? []}
          scroll={{ x: 1100 }}
          pagination={{
            current: page,
            pageSize: 50,
            total: data?.total ?? 0,
            onChange: setPage,
            showSizeChanger: false,
            showTotal: (n) => `共 ${n} 筆`,
          }}
          locale={{ emptyText: <div className="empty-note">沒有符合條件的紀錄</div> }}
          expandable={{
            expandedRowRender: (e) => (
              <dl className="kv" style={{ margin: '4px 0 4px 32px' }}>
                {Object.entries(e.detail).map(([k, v]) => (
                  <div key={k} style={{ display: 'contents' }}>
                    <dt>{k}</dt>
                    <dd>{String(v)}</dd>
                  </div>
                ))}
                <dt>來源 IP</dt>
                <dd className="num">{e.clientIp ?? '系統排程'}</dd>
                <dt>雜湊值</dt>
                <dd className="num" style={{ fontSize: 12 }}>
                  {e.hash}
                </dd>
              </dl>
            ),
          }}
          columns={[
            { title: '編號', dataIndex: 'id', className: 'num', width: 76 },
            { title: '時間', dataIndex: 'occurredAt', className: 'num nowrap', width: 170, render: dateTime },
            { title: '動作', dataIndex: 'actionLabel', width: 170 },
            {
              title: '單號',
              dataIndex: 'permitNo',
              width: 170,
              render: (no: string | null, e) =>
                no && e.permitId ? (
                  <Link className="permit-no" to={`/permits/${e.permitId}`}>
                    {no}
                  </Link>
                ) : (
                  <span className="muted">—</span>
                ),
            },
            {
              title: '人員',
              key: 'actor',
              width: 190,
              render: (_, e) => `${e.actorName}${e.actorEmpNo !== 'SYSTEM' ? `（${e.actorEmpNo}）` : ''}`,
            },
            { title: '身分', dataIndex: 'actorRole', width: 100 },
            {
              title: '摘要',
              key: 'detail',
              ellipsis: true,
              render: (_, e) =>
                Object.entries(e.detail)
                  .slice(0, 2)
                  .map(([k, v]) => `${k}：${String(v)}`)
                  .join('　'),
            },
          ]}
        />
      </Panel>
        </>
      )}
    </>
  )
}
