import { PlusOutlined } from '@ant-design/icons'
import { Alert, Button, Table } from 'antd'
import type { ColumnsType } from 'antd/es/table'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api'
import { useMe } from '../auth'
import { PageHead, Panel, PermitNoLink, StatusTag, useLoad } from '../components/common'
import type { Dashboard, Summary } from '../types'

export const summaryColumns: ColumnsType<Summary> = [
  { title: '單號', dataIndex: 'permitNo', render: (_, r) => <PermitNoLink row={r} />, width: 190 },
  { title: '申請日期', dataIndex: 'applyDate', className: 'num nowrap', width: 110 },
  { title: '攜出對象', dataIndex: 'recipientName', ellipsis: true },
  { title: '貨品名稱', dataIndex: 'itemNames', ellipsis: true },
  { title: '數量', dataIndex: 'quantitySummary', className: 'num', width: 130 },
  { title: '狀態', dataIndex: 'status', render: (s: Summary['status']) => <StatusTag status={s} />, width: 120 },
]

export default function DashboardPage() {
  const me = useMe()
  const navigate = useNavigate()
  const { data, loading, error } = useLoad(() => api.get<Dashboard>('/api/dashboard'), [])

  const c = data?.counts
  const strip = [
    { label: '我的草稿', n: data?.drafts ?? 0, to: '/drafts' },
    { label: '待簽核', n: c?.PENDING ?? 0, to: '/history?scope=mine&status=PENDING' },
    { label: '已核准（待出廠）', n: c?.APPROVED ?? 0, to: '/history?scope=mine&status=APPROVED' },
    { label: '退回（待修改）', n: c?.RETURNED ?? 0, to: '/history?scope=mine&status=RETURNED', alert: (c?.RETURNED ?? 0) > 0 },
    { label: '已出廠', n: c?.EXITED ?? 0, to: '/history?scope=mine&status=EXITED' },
  ]

  return (
    <>
      <PageHead
        title={`${me.name}，您好`}
        desc={`${me.deptName ?? ''}${me.title ? `　${me.title}` : ''}`}
        extra={
          <Button type="primary" size="large" icon={<PlusOutlined />} onClick={() => navigate('/permits/new')}>
            新增放行單
          </Button>
        }
      />

      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}

      {!!data?.approvalsPending && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          title={
            <>
              有 {data.approvalsPending} 張放行單等您簽核。<Link to="/approvals">前往主管簽核</Link>
            </>
          }
        />
      )}
      {!!c?.RETURNED && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={
            <>
              有 {c.RETURNED} 張放行單被退回，修改後才能重新送審。<Link to="/history?scope=mine&status=RETURNED">查看退回的單</Link>
            </>
          }
        />
      )}
      {!!data?.recentExpired && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={
            <>
              最近 7 天有 {data.recentExpired} 張放行單核准後逾期未出廠，已失效。
              <Link to="/history?scope=mine&status=EXPIRED">查看失效的單</Link>
            </>
          }
        />
      )}

      <nav className="status-strip" aria-label="我的放行單狀態">
        {strip.map((s) => (
          <Link key={s.label} to={s.to} data-alert={s.alert ? 'true' : undefined}>
            <div className="n">{s.n}</div>
            <div className="l">{s.label}</div>
          </Link>
        ))}
      </nav>

      <div style={{ height: 20 }} />

      <Panel title="最新放行單" extra={<Link to="/history?scope=mine">查看全部</Link>} flush>
        <Table<Summary>
          rowKey="id"
          loading={loading}
          columns={[
            ...summaryColumns,
            { title: '操作', key: 'op', width: 80, render: (_, r) => <Link to={`/permits/${r.id}`}>查看</Link> },
          ]}
          dataSource={data?.recent ?? []}
          pagination={false}
          scroll={{ x: 860 }}
          locale={{
            emptyText: (
              <div className="empty-note">
                <strong>還沒有放行單</strong>
                按右上角「新增放行單」開始第一張申請。
              </div>
            ),
          }}
        />
      </Panel>
    </>
  )
}
