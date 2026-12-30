import { DownloadOutlined, SearchOutlined } from '@ant-design/icons'
import { Alert, Button, DatePicker, Input, Segmented, Select, Space, Table } from 'antd'
import dayjs from 'dayjs'
import { useMemo } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api } from '../api'
import { useAuth, useMeta } from '../auth'
import { PageHead, Panel, PermitNoLink, StatusTag, useLoad } from '../components/common'
import { dateTimeMinute } from '../format'
import type { Page, Summary } from '../types'

/**
 * 歷史查詢（FR-11）：日期區間＋關鍵字，並依角色限定範圍。
 * 查詢條件放在網址上，重新整理或把網址傳給同事（同樣受權限限制）都會得到相同條件。
 */
/** 與後端相同的上限：CSV 一次最多匯出的筆數。 */
const EXPORT_MAX_ROWS = 20000

export default function HistoryPage() {
  const meta = useMeta()
  const { has } = useAuth()
  const [sp, setSp] = useSearchParams()

  const scopes = useMemo(() => {
    const list = [{ value: 'mine', label: '我送出的' }]
    if (has('MANAGER')) {
      list.push({ value: 'dept', label: '本單位' })
      list.push({ value: 'approver', label: '我簽核的' })
    }
    if (has('GA', 'ADMIN')) {
      list.push({ value: 'all', label: '全部單位' })
    }
    return list
  }, [has])

  // 預設看自己身分能看的最大範圍：總務看全部單位，主管看本單位，經辦看自己送出的
  const defaultScope = has('GA', 'ADMIN') ? 'all' : has('MANAGER') ? 'dept' : 'mine'
  const scope = scopes.some((s) => s.value === sp.get('scope')) ? (sp.get('scope') as string) : defaultScope
  const params = {
    scope,
    status: sp.get('status') ?? '',
    source: sp.get('source') ?? '',
    dateField: sp.get('dateField') ?? 'APPLY',
    from: sp.get('from') ?? '',
    to: sp.get('to') ?? '',
    keyword: sp.get('keyword') ?? '',
    permitNo: sp.get('permitNo') ?? '',
    page: Number(sp.get('page') ?? '1'),
    size: Number(sp.get('size') ?? '20'),
  }
  const key = JSON.stringify(params)
  const { data, loading, error } = useLoad(() => api.get<Page<Summary>>('/api/permits', params), [key])

  const update = (changes: Record<string, string | number | undefined>) => {
    const next = new URLSearchParams(sp)
    for (const [k, v] of Object.entries(changes)) {
      if (v === undefined || v === '' || v === null) {
        next.delete(k)
      } else {
        next.set(k, String(v))
      }
    }
    if (!('page' in changes)) {
      next.delete('page')
    }
    setSp(next, { replace: true })
  }

  const { page: _page, size: _size, ...exportParams } = params
  void _page
  void _size

  return (
    <>
      <PageHead title="歷史查詢" desc="已出廠的放行單、簽核紀錄與附件至少保存兩年。查詢範圍依您的身分而定。" />

      <Panel>
        <div className="filter-row">
          {scopes.length > 1 && (
            <div className="f">
              範圍
              <Segmented options={scopes} value={scope} onChange={(v) => update({ scope: v as string })} />
            </div>
          )}
          <div className="f">
            日期
            <Space.Compact>
              <Select
                style={{ width: 132 }}
                value={params.dateField}
                onChange={(v) => update({ dateField: v })}
                options={[
                  { value: 'APPLY', label: '申請日期' },
                  { value: 'EXPECTED', label: '預計出廠日期' },
                  { value: 'EXIT', label: '實際出廠日期' },
                  { value: 'EXPIRE', label: '失效日期' },
                ]}
                aria-label="日期類別"
              />
              <DatePicker.RangePicker
                value={[params.from ? dayjs(params.from) : null, params.to ? dayjs(params.to) : null]}
                onChange={(v) =>
                  update({ from: v?.[0]?.format('YYYY-MM-DD') ?? '', to: v?.[1]?.format('YYYY-MM-DD') ?? '' })
                }
                allowEmpty={[true, true]}
                presets={[
                  { label: '今天', value: [dayjs(), dayjs()] },
                  { label: '近 7 天', value: [dayjs().subtract(6, 'day'), dayjs()] },
                  { label: '近 30 天', value: [dayjs().subtract(29, 'day'), dayjs()] },
                  { label: '本月', value: [dayjs().startOf('month'), dayjs()] },
                ]}
              />
            </Space.Compact>
          </div>
          <div className="f">
            狀態
            <Select
              style={{ width: 150 }}
              allowClear
              placeholder="全部"
              value={params.status || undefined}
              onChange={(v) => update({ status: v ?? '' })}
              options={meta.statuses.map((s) => ({ value: s.code, label: s.label }))}
            />
          </div>
          <div className="f">
            來源
            <Select
              style={{ width: 130 }}
              allowClear
              placeholder="全部"
              value={params.source || undefined}
              onChange={(v) => update({ source: v ?? '' })}
              options={[
                { value: 'ONLINE', label: '線上申請' },
                { value: 'PAPER', label: '紙本補登' },
              ]}
            />
          </div>
          <div className="f">
            單號
            <Input.Search
              key={`no-${params.permitNo}`}
              style={{ width: 190 }}
              allowClear
              defaultValue={params.permitNo}
              placeholder="系統單號或紙本單號"
              onSearch={(v) => update({ permitNo: v.trim() })}
            />
          </div>
          <div className="f">
            關鍵字
            <Input.Search
              key={`kw-${params.keyword}`}
              style={{ width: 240 }}
              allowClear
              defaultValue={params.keyword}
              placeholder="申請人、攜出對象、貨品、備註"
              enterButton={<SearchOutlined />}
              onSearch={(v) => update({ keyword: v.trim() })}
            />
          </div>
        </div>
      </Panel>

      {error && <Alert type="error" showIcon title={error} style={{ margin: '16px 0' }} />}

      <Panel
        title={`查詢結果　${data ? `${data.total} 筆` : ''}`}
        extra={
          data && data.total > EXPORT_MAX_ROWS ? (
            <span className="muted">超過 {EXPORT_MAX_ROWS.toLocaleString()} 筆，請縮小日期範圍後再匯出</span>
          ) : (
            <Button icon={<DownloadOutlined />} href={api.url('/api/permits/export', exportParams)} disabled={!data?.total}>
              匯出 CSV
            </Button>
          )
        }
        flush
      >
        <Table<Summary>
          rowKey="id"
          loading={loading}
          dataSource={data?.items ?? []}
          scroll={{ x: 1060 }}
          pagination={{
            current: params.page,
            pageSize: params.size,
            total: data?.total ?? 0,
            showSizeChanger: true,
            pageSizeOptions: [20, 50, 100],
            showTotal: (t) => `共 ${t} 筆`,
            onChange: (page, size) => update({ page, size }),
          }}
          locale={{
            emptyText: (
              <div className="empty-note">
                <strong>沒有符合條件的放行單</strong>
                請調整日期、狀態或關鍵字後再查一次。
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
                    申請 {r.applyDate}
                  </div>
                </>
              ),
            },
            ...(scope === 'mine'
              ? []
              : [
                  {
                    title: '申請人',
                    key: 'applicant',
                    width: 110,
                    render: (_: unknown, r: Summary) => (
                      <>
                        {r.applicantName}
                        <div className="muted" style={{ fontSize: 12.5 }}>
                          {r.deptName}
                        </div>
                      </>
                    ),
                  },
                ]),
            { title: '攜出對象', dataIndex: 'recipientName', width: 200 },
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
            { title: '核准主管', dataIndex: 'approverName', width: 96 },
            {
              title: '出廠',
              key: 'exit',
              className: 'num nowrap',
              width: 150,
              render: (_, r) =>
                r.source === 'PAPER' && r.status === 'EXITED'
                  ? r.paperExitDate
                  : r.exitedAt
                    ? dateTimeMinute(r.exitedAt)
                    : <span className="muted">預計 {r.expectedExitDate}</span>,
            },
            { title: '狀態', dataIndex: 'status', width: 110, render: (s: Summary['status']) => <StatusTag status={s} /> },
            { title: '操作', key: 'op', width: 70, fixed: 'right', render: (_, r) => <Link to={`/permits/${r.id}`}>查看</Link> },
          ]}
        />
      </Panel>
    </>
  )
}
