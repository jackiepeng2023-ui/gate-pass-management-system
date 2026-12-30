import { App, Button, Space, Table, Tabs } from 'antd'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useAuth, useMeta } from '../auth'
import { PageHead, Panel, PermitNoLink, StatusTag, useLoad, useReasonPrompt } from '../components/common'
import { dateTimeMinute } from '../format'
import type { Detail, Page, Summary } from '../types'

const TABS = {
  pending: { status: 'PENDING', label: '待審核' },
  done: { status: 'APPROVED,EXITED,EXPIRED', label: '已審核' },
  returned: { status: 'RETURNED', label: '退回' },
} as const

type TabKey = keyof typeof TABS

/** 主管簽核（FR-03）：只列出指定給自己的單；可核准或退回，並查看簽核歷程。 */
export default function ApprovalsPage() {
  const meta = useMeta()
  const { message, modal } = App.useApp()
  const { badges, refreshBadges } = useAuth()
  const reason = useReasonPrompt()
  const [tab, setTab] = useState<TabKey>('pending')
  const [page, setPage] = useState(1)
  const [busyId, setBusyId] = useState<number | null>(null)
  const { data, loading, reload } = useLoad(
    () => api.get<Page<Summary>>('/api/permits', { scope: 'approver', status: TABS[tab].status, page, size: 20 }),
    [tab, page],
  )

  const done = (text: string) => {
    message.success(text)
    reload()
    refreshBadges()
  }

  const approve = (r: Summary) => {
    const paper = r.source === 'PAPER'
    modal.confirm({
      title: paper ? `審核通過紙本補登單 ${r.permitNo}？` : `核准放行單 ${r.permitNo}？`,
      content: (
        <dl className="kv" style={{ marginTop: 12 }}>
          <dt>申請人</dt>
          <dd>
            {r.applicantName}（{r.deptName}）
          </dd>
          <dt>攜出對象</dt>
          <dd>
            {r.recipientTypeLabel}　{r.recipientName}
          </dd>
          <dt>貨品</dt>
          <dd>{r.itemNames}</dd>
          <dt>數量</dt>
          <dd>{r.quantitySummary}</dd>
          {!paper && (
            <>
              <dt>有效期間</dt>
              <dd>核准後 {meta.validityDays} 個日曆天，逾期自動失效</dd>
            </>
          )}
        </dl>
      ),
      okText: paper ? '審核通過' : '核准',
      cancelText: '取消',
      onOk: async () => {
        setBusyId(r.id)
        try {
          await api.post<Detail>(`/api/permits/${r.id}/approve`, { version: r.version })
          done(paper ? `${r.permitNo} 已審核留存` : `${r.permitNo} 已核准`)
        } catch (e) {
          message.error(errorMessage(e))
          reload()
        } finally {
          setBusyId(null)
        }
      },
    })
  }

  const returnIt = (r: Summary) =>
    reason.open({
      title: `退回 ${r.permitNo}`,
      label: '退回原因',
      placeholder: '請寫明需要修改的地方，經辦會依此修改後重新送審',
      okText: '退回',
      danger: true,
      onSubmit: async (text) => {
        await api.post<Detail>(`/api/permits/${r.id}/return`, { reason: text, version: r.version })
        done(`${r.permitNo} 已退回`)
      },
    })

  return (
    <>
      <PageHead title="主管簽核" desc="這裡只會出現經辦指定由您簽核的放行單。核准後警衛才查得到，放行單才能列印出廠。" />
      <Panel flush>
        <Tabs
          activeKey={tab}
          onChange={(k) => {
            setTab(k as TabKey)
            setPage(1)
          }}
          tabBarStyle={{ padding: '0 20px', marginBottom: 0 }}
          items={(Object.keys(TABS) as TabKey[]).map((k) => ({
            key: k,
            label: k === 'pending' && badges.approvals > 0 ? `${TABS[k].label}（${badges.approvals}）` : TABS[k].label,
          }))}
        />
        <Table<Summary>
          rowKey="id"
          loading={loading}
          dataSource={data?.items ?? []}
          scroll={{ x: 1040 }}
          pagination={{
            current: page,
            pageSize: 20,
            total: data?.total ?? 0,
            onChange: setPage,
            hideOnSinglePage: true,
            showTotal: (t) => `共 ${t} 筆`,
          }}
          locale={{
            emptyText: (
              <div className="empty-note">
                <strong>{tab === 'pending' ? '目前沒有待您簽核的放行單' : '沒有資料'}</strong>
                {tab === 'pending' && '有新的申請指定給您時，會出現在這裡，並以電子郵件通知。'}
              </div>
            ),
          }}
          columns={[
            {
              title: '單號',
              dataIndex: 'permitNo',
              width: 190,
              render: (_, r) => (
                <>
                  <PermitNoLink row={r} />
                  <div className="muted num" style={{ fontSize: 12.5 }}>
                    送審 {dateTimeMinute(r.submittedAt)}
                  </div>
                </>
              ),
            },
            {
              title: '申請人',
              key: 'applicant',
              width: 110,
              render: (_, r) => (
                <>
                  {r.applicantName}
                  <div className="muted" style={{ fontSize: 12.5 }}>
                    {r.deptName}
                  </div>
                </>
              ),
            },
            {
              title: '攜出對象',
              key: 'recipient',
              width: 200,
              render: (_, r) => (
                <>
                  {r.recipientName}
                  <div className="muted" style={{ fontSize: 12.5 }}>
                    {r.recipientTypeLabel}
                  </div>
                </>
              ),
            },
            {
              title: '貨品與數量',
              key: 'items',
              render: (_, r) => (
                <>
                  {r.itemNames}
                  <div className="muted num" style={{ fontSize: 12.5 }}>
                    {r.quantitySummary}
                  </div>
                </>
              ),
            },
            {
              title: tab === 'pending' ? '預計出廠' : '出廠／期限',
              key: 'date',
              className: 'num nowrap',
              width: 140,
              render: (_, r) =>
                r.source === 'PAPER'
                  ? `已於 ${r.paperExitDate} 出廠`
                  : r.exitedAt
                    ? dateTimeMinute(r.exitedAt)
                    : r.expectedExitDate,
            },
            { title: '狀態', dataIndex: 'status', width: 104, render: (s: Summary['status']) => <StatusTag status={s} /> },
            {
              title: '操作',
              key: 'op',
              width: tab === 'pending' ? 196 : 76,
              fixed: 'right',
              render: (_, r) =>
                tab === 'pending' ? (
                  <Space>
                    <Button type="primary" size="small" loading={busyId === r.id} onClick={() => approve(r)}>
                      {r.source === 'PAPER' ? '審核通過' : '核准'}
                    </Button>
                    <Button danger size="small" onClick={() => returnIt(r)}>
                      退回
                    </Button>
                    <Link to={`/permits/${r.id}`}>查看</Link>
                  </Space>
                ) : (
                  <Link to={`/permits/${r.id}`}>查看</Link>
                ),
            },
          ]}
        />
      </Panel>
      {reason.node}
    </>
  )
}
