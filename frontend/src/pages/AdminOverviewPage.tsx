import { DownloadOutlined } from '@ant-design/icons'
import { Alert, Button, Col, DatePicker, Row, Segmented, Table } from 'antd'
import dayjs from 'dayjs'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { PageHead, Panel, useLoad } from '../components/common'
import DailyChart from '../components/DailyChart'
import { addDays, today } from '../format'
import type { DailyRow, DeptRow, Stats } from '../types'

type Preset = 'week' | 'month' | 'custom'

/**
 * 基本管理／統計（FR-05「依日期進行單據數量統計，以便總務單位安排相關人力」）。
 * 期間篩選放在最上方一列，下方所有數字、圖與表都依同一個期間計算。
 */
export default function AdminOverviewPage() {
  const t = today()
  const [preset, setPreset] = useState<Preset>('week')
  const [range, setRange] = useState<[string, string]>([addDays(t, -7), addDays(t, 7)])
  const { data, loading, error } = useLoad(
    () => api.get<Stats>('/api/admin/stats', { from: range[0], to: range[1] }),
    [range[0], range[1]],
  )

  const choose = (p: Preset) => {
    setPreset(p)
    if (p === 'week') {
      setRange([addDays(t, -7), addDays(t, 7)])
    } else if (p === 'month') {
      setRange([addDays(t, -29), addDays(t, 7)])
    }
  }

  const c = data?.cards
  const appliedInRange = (data?.departments ?? []).reduce((sum, d) => sum + d.total, 0)
  const tiles = c
    ? [
        { l: '今日申請', n: c.appliedToday, u: '張' },
        { l: '待主管簽核', n: c.pendingApproval, u: '張' },
        { l: '已核准待出廠', n: c.awaitingExit, u: '張' },
        { l: '今日已出廠', n: c.exitedToday, u: '張' },
        { l: '今日預計出廠', n: c.expectedToday, u: '張' },
        { l: '明日預計出廠', n: c.expectedTomorrow, u: '張' },
        { l: '期間內逾期失效', n: c.expiredInRange, u: '張', warn: c.expiredInRange > 0 },
      ]
    : []

  return (
    <>
      <PageHead title="基本管理／統計" desc="依日期統計放行單數量，用來安排警衛與總務人力。" />

      <div className="filter-row" style={{ marginBottom: 16 }}>
        <div className="f">
          統計期間
          <Segmented
            value={preset}
            onChange={(v) => choose(v as Preset)}
            options={[
              { value: 'week', label: '前後 7 天' },
              { value: 'month', label: '近 30 天＋未來 7 天' },
              { value: 'custom', label: '自訂' },
            ]}
          />
        </div>
        <div className="f">
          &nbsp;
          <DatePicker.RangePicker
            value={[dayjs(range[0]), dayjs(range[1])]}
            allowClear={false}
            onChange={(v) => {
              if (v?.[0] && v?.[1]) {
                setPreset('custom')
                setRange([v[0].format('YYYY-MM-DD'), v[1].format('YYYY-MM-DD')])
              }
            }}
          />
        </div>
        <div className="f" style={{ marginLeft: 'auto' }}>
          &nbsp;
          {appliedInRange > 20000 ? (
            <span className="muted">期間內超過 20,000 張，請縮短期間後再匯出</span>
          ) : (
            <Button
              icon={<DownloadOutlined />}
              disabled={appliedInRange === 0}
              href={api.url('/api/permits/export', { scope: 'all', dateField: 'APPLY', from: range[0], to: range[1] })}
            >
              匯出期間內的放行單（CSV）
            </Button>
          )}
        </div>
      </div>

      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}

      <div className="tiles" style={{ opacity: loading ? 0.6 : 1 }}>
        {tiles.map((x) => (
          <div className="tile" key={x.l} data-tone={x.warn ? 'warn' : undefined}>
            <div className="l">{x.l}</div>
            <div className="n">
              {x.n}
              <small>{x.u}</small>
            </div>
          </div>
        ))}
      </div>

      <Row gutter={[20, 20]} style={{ marginTop: 20, opacity: loading ? 0.6 : 1 }}>
        <Col xs={24} xl={12}>
          <Panel>
            <DailyChart
              title="每日預計出廠張數"
              subtitle="依放行單填寫的預計出廠日期計算（待簽核、已核准與已出廠）"
              rows={data?.daily ?? []}
              field="expected"
              unitLabel="張預計出廠"
              today={t}
            />
          </Panel>
        </Col>
        <Col xs={24} xl={12}>
          <Panel>
            <DailyChart
              title="每日實際出廠張數"
              subtitle="警衛確認出廠的張數，含紙本補登留存"
              rows={data?.daily ?? []}
              field="exited"
              unitLabel="張已出廠"
              today={t}
            />
          </Panel>
        </Col>
      </Row>

      <Row gutter={[20, 20]} style={{ marginTop: 20 }}>
        <Col xs={24} xl={12}>
          <Panel title="每日統計" hint="圖表的數字都在這張表裡" flush>
            <Table<DailyRow>
              rowKey="date"
              size="small"
              loading={loading}
              dataSource={data?.daily ?? []}
              pagination={false}
              scroll={{ y: 420 }}
              rowClassName={(r) => (r.date === t ? 'row-today' : '')}
              columns={[
                { title: '日期', dataIndex: 'date', className: 'num nowrap', render: (d: string) => (d === t ? `${d}（今天）` : d) },
                { title: '申請', dataIndex: 'applied', className: 'num', align: 'right', width: 80 },
                { title: '核准', dataIndex: 'approved', className: 'num', align: 'right', width: 80 },
                { title: '預計出廠', dataIndex: 'expected', className: 'num', align: 'right', width: 96 },
                { title: '實際出廠', dataIndex: 'exited', className: 'num', align: 'right', width: 96 },
                { title: '逾期失效', dataIndex: 'expired', className: 'num', align: 'right', width: 96 },
              ]}
            />
          </Panel>
        </Col>
        <Col xs={24} xl={12}>
          <Panel title="各單位申請統計" hint={`申請日期在 ${range[0]} 到 ${range[1]} 之間`} flush>
            <Table<DeptRow>
              rowKey="deptName"
              size="small"
              loading={loading}
              dataSource={data?.departments ?? []}
              pagination={false}
              scroll={{ x: 500 }}
              locale={{ emptyText: <div className="empty-note">期間內沒有申請</div> }}
              columns={[
                { title: '單位', dataIndex: 'deptName' },
                { title: '申請', dataIndex: 'total', className: 'num', align: 'right', width: 56 },
                { title: '待簽核', dataIndex: 'pending', className: 'num', align: 'right', width: 66 },
                { title: '已核准', dataIndex: 'approved', className: 'num', align: 'right', width: 66 },
                { title: '已出廠', dataIndex: 'exited', className: 'num', align: 'right', width: 66 },
                { title: '退回', dataIndex: 'returned', className: 'num', align: 'right', width: 56 },
                { title: '作廢', dataIndex: 'cancelled', className: 'num', align: 'right', width: 56 },
                { title: '失效', dataIndex: 'expired', className: 'num', align: 'right', width: 56 },
              ]}
            />
          </Panel>
          <div style={{ marginTop: 12 }}>
            <Link to="/history?scope=all">到歷史查詢看全部單位的放行單</Link>
          </div>
        </Col>
      </Row>
    </>
  )
}
