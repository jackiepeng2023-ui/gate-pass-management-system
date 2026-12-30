import { BarcodeOutlined, CheckCircleFilled, CloseCircleFilled, InfoCircleFilled } from '@ant-design/icons'
import { App, Button, Col, Input, Row, Table } from 'antd'
import type { InputRef } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { api, errorMessage } from '../api'
import { useAuth } from '../auth'
import { PageHead, Panel, StatusTag, useLoad, useReasonPrompt } from '../components/common'
import { dateTime, quantity, totalsByUnit, validUntil } from '../format'
import type { GateLookup, GateOverview, Inspection, Summary } from '../types'

const VERDICT: Record<GateLookup['tone'], string> = {
  success: '可放行',
  warning: '已出廠',
  error: '不得放行',
}

/**
 * 警衛出廠查驗（FR-04、05、06）。
 * 條碼槍等同鍵盤：掃描後會輸入單號並送出 Enter。輸入框隨時保持在可輸入狀態，掃完一張就能接著掃下一張。
 * 以按鍵間隔判斷這次是掃描還是手動輸入，記錄在查驗紀錄中。
 */
export default function GatePage() {
  const { message, modal } = App.useApp()
  const { refreshBadges } = useAuth()
  const reason = useReasonPrompt()
  const inputRef = useRef<InputRef>(null)
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<GateLookup | null>(null)
  const [method, setMethod] = useState<'SCAN' | 'MANUAL'>('MANUAL')
  const [checked, setChecked] = useState<Set<number>>(new Set())
  const keyTimes = useRef<number[]>([])
  const overview = useLoad(() => api.get<GateOverview>('/api/gate/overview'), [])

  const lookupSeq = useRef(0)

  // 只確保輸入框有焦點，不選取或更動裡面的文字：警衛可能已經在掃下一張
  const focusInput = useCallback(() => {
    window.setTimeout(() => inputRef.current?.focus(), 50)
  }, [])

  useEffect(() => {
    focusInput()
  }, [focusInput])

  const lookup = async (raw: string, how: 'SCAN' | 'MANUAL') => {
    const no = raw.trim()
    if (!no) {
      message.info('請掃描條碼或輸入放行單單號')
      focusInput()
      return
    }
    // 送出查詢的同時就清空輸入框，上一張還在查詢時也能接著掃下一張；
    // 連續查詢時只顯示最後一次的結果，較早的回應晚到也不會蓋掉它。
    const mine = ++lookupSeq.current
    setText('')
    keyTimes.current = []
    setBusy(true)
    try {
      const r = await api.get<GateLookup>('/api/gate/lookup', { no })
      if (mine !== lookupSeq.current) {
        return
      }
      setResult(r)
      setMethod(how)
      setChecked(new Set())
    } catch (e) {
      if (mine === lookupSeq.current) {
        message.error(errorMessage(e))
      }
    } finally {
      if (mine === lookupSeq.current) {
        setBusy(false)
      }
      focusInput()
    }
  }

  /** 條碼槍輸入速度遠快於人手：整串字元的平均間隔小於 35 毫秒視為掃描。 */
  const detectMethod = (): 'SCAN' | 'MANUAL' => {
    const t = keyTimes.current
    keyTimes.current = []
    if (t.length < 6) {
      return 'MANUAL'
    }
    const avg = (t[t.length - 1] - t[0]) / (t.length - 1)
    return avg < 35 ? 'SCAN' : 'MANUAL'
  }

  const permit = result?.permit ?? null
  const allChecked = !!permit && permit.items.every((i) => checked.has(i.lineNo))

  const toggle = (lineNo: number) => {
    setChecked((prev) => {
      const next = new Set(prev)
      if (next.has(lineNo)) {
        next.delete(lineNo)
      } else {
        next.add(lineNo)
      }
      return next
    })
  }

  const afterAction = (r: GateLookup, toast: string) => {
    setResult(r)
    setChecked(new Set())
    message.success(toast)
    overview.reload()
    refreshBadges()
    focusInput()
  }

  const confirmExit = () => {
    if (!permit) {
      return
    }
    modal.confirm({
      title: `確認 ${permit.permitNo} 出廠？`,
      content: `已逐項核對 ${permit.items.length} 項貨品（${totalsByUnit(permit.items)}）。確認後不可重複放行。`,
      okText: '確認出廠',
      cancelText: '再檢查一次',
      onOk: async () => {
        try {
          const r = await api.post<GateLookup>(`/api/gate/${permit.id}/exit`, {
            version: permit.version,
            method,
            checkedLines: Array.from(checked),
          })
          afterAction(r, `${permit.permitNo} 已確認出廠`)
        } catch (e) {
          message.error(errorMessage(e))
          lookup(permit.permitNo, method)
        }
      },
    })
  }

  const returnIt = () => {
    if (!permit) {
      return
    }
    reason.open({
      title: `退回 ${permit.permitNo} 給經辦`,
      label: '不符的情形',
      placeholder: '例如：實際為 4 台，單上為 3 台',
      okText: '退回經辦',
      danger: true,
      onSubmit: async (text) => {
        const r = await api.post<GateLookup>(`/api/gate/${permit.id}/return`, {
          reason: text,
          version: permit.version,
          method,
        })
        afterAction(r, `${permit.permitNo} 已退回經辦，本單不得放行`)
      },
    })
  }

  return (
    <>
      <PageHead
        title="出廠查驗"
        desc="掃描貨品上放行單的條碼，或輸入單號。只有主管已核准、尚未出廠且在有效期限內的放行單可以放行。"
      />

      <Panel>
        <form
          className="scan-box"
          onSubmit={(e) => {
            e.preventDefault()
            lookup(text, detectMethod())
          }}
        >
          <Input
            ref={inputRef}
            value={text}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key.length === 1) {
                keyTimes.current.push(performance.now())
              }
            }}
            prefix={<BarcodeOutlined />}
            placeholder="掃描條碼或輸入單號"
            aria-label="放行單單號"
            autoComplete="off"
            autoCapitalize="characters"
            spellCheck={false}
            maxLength={50}
            allowClear
          />
          {/* 不使用按鈕的載入狀態：載入中的按鈕會擋下 Enter 送出，條碼槍接著掃的下一張就送不出去 */}
          <Button type="primary" htmlType="submit" aria-busy={busy}>
            查詢
          </Button>
        </form>
      </Panel>

      {result && (
        <div style={{ marginTop: 20 }} aria-live="polite">
          <div className="verdict" data-tone={result.tone} role="status">
            {result.tone === 'success' ? (
              <CheckCircleFilled />
            ) : result.tone === 'warning' ? (
              <InfoCircleFilled />
            ) : (
              <CloseCircleFilled />
            )}
            <div>
              <div className="big">
                {result.found ? VERDICT[result.tone] : '查無此單'}
                {result.statusLabel && result.tone !== 'success' && result.tone !== 'warning' ? `（${result.statusLabel}）` : ''}
              </div>
              <div className="msg">{result.message}</div>
            </div>
          </div>

          {permit && (
            <section className="panel">
              <div className="panel-head">
                <div>
                  <h2>
                    <span className="permit-no">{permit.permitNo}</span>
                    {permit.source === 'PAPER' && <span className="tag-paper">紙本補登　{permit.paperSerial}</span>}
                  </h2>
                  <div className="hint">
                    {permit.applicantName}（{permit.deptName}）申請　核准主管 {permit.approverName}
                    {permit.approvedAt ? `　${dateTime(permit.approvedAt)} 核准` : ''}
                  </div>
                </div>
                <StatusTag status={permit.status} />
              </div>
              <div className="panel-body" style={{ paddingBottom: 12 }}>
                <dl className="kv">
                  <dt>攜出對象</dt>
                  <dd>
                    <strong>{permit.recipientName}</strong>
                    {permit.recipientPhone ? `　${permit.recipientPhone}` : ''}
                  </dd>
                  {permit.purpose && (
                    <>
                      <dt>事由</dt>
                      <dd>{permit.purpose}</dd>
                    </>
                  )}
                  {permit.remark && (
                    <>
                      <dt>備註</dt>
                      <dd>{permit.remark}</dd>
                    </>
                  )}
                  {permit.status === 'APPROVED' && (
                    <>
                      <dt>有效期限</dt>
                      <dd className="num">{validUntil(permit.expiresAt)}</dd>
                    </>
                  )}
                  {permit.exitedAt && permit.source !== 'PAPER' && (
                    <>
                      <dt>出廠</dt>
                      <dd className="num">
                        {dateTime(permit.exitedAt)}　{permit.exitedByName}
                      </dd>
                    </>
                  )}
                </dl>
              </div>
              <ul className="check-list" aria-label="貨品明細">
                {permit.items.map((it) => (
                  <li key={it.lineNo} data-checked={result.canExit && checked.has(it.lineNo) ? 'true' : undefined}>
                    <label>
                      {result.canExit ? (
                        <input
                          type="checkbox"
                          checked={checked.has(it.lineNo)}
                          onChange={() => toggle(it.lineNo)}
                          aria-label={`第 ${it.lineNo} 項 ${it.name} ${quantity(it.quantity)} ${it.unit} 相符`}
                        />
                      ) : (
                        <span className="muted num">{it.lineNo}</span>
                      )}
                      <span>
                        <span className="name">{it.name}</span>
                        {(it.spec || it.remark) && (
                          <div className="spec">{[it.spec, it.remark].filter(Boolean).join('　')}</div>
                        )}
                      </span>
                      <span className="qty">
                        {quantity(it.quantity)}
                        <small>{it.unit}</small>
                      </span>
                    </label>
                  </li>
                ))}
              </ul>
              {result.canExit && (
                <div className="gate-actions">
                  <Button type="primary" disabled={!allChecked} onClick={confirmExit}>
                    {allChecked ? '確認出廠' : `請逐項核對（${checked.size}／${permit.items.length}）`}
                  </Button>
                  <Button danger onClick={returnIt}>
                    貨品不符，退回經辦
                  </Button>
                </div>
              )}
            </section>
          )}
        </div>
      )}

      <Row gutter={[20, 20]} style={{ marginTop: 20 }}>
        <Col xs={24} xl={12}>
          <Panel
            title={`待出廠　${overview.data?.awaitingCount ?? 0} 張`}
            hint="已核准、尚未出廠的放行單。未核准的單不會出現在這裡。"
            flush
          >
            <Table<Summary>
              rowKey="id"
              size="small"
              loading={overview.loading}
              dataSource={overview.data?.awaiting ?? []}
              pagination={false}
              scroll={{ x: 520, y: 320 }}
              locale={{ emptyText: <div className="empty-note">目前沒有待出廠的放行單</div> }}
              columns={[
                {
                  title: '單號',
                  dataIndex: 'permitNo',
                  width: 170,
                  render: (no: string) => (
                    <Button type="link" style={{ padding: 0 }} className="permit-no" onClick={() => lookup(no, 'MANUAL')}>
                      {no}
                    </Button>
                  ),
                },
                { title: '攜出對象', dataIndex: 'recipientName', ellipsis: true },
                { title: '數量', dataIndex: 'quantitySummary', className: 'num', width: 110 },
                { title: '預計出廠', dataIndex: 'expectedExitDate', className: 'num nowrap', width: 104 },
              ]}
            />
          </Panel>
        </Col>
        <Col xs={24} xl={12}>
          <Panel title="近期查驗紀錄" flush>
            <Table<Inspection>
              rowKey="id"
              size="small"
              loading={overview.loading}
              dataSource={overview.data?.recent ?? []}
              pagination={false}
              scroll={{ x: 560, y: 320 }}
              locale={{ emptyText: <div className="empty-note">尚無查驗紀錄</div> }}
              columns={[
                { title: '查驗時間', dataIndex: 'inspectedAt', className: 'num nowrap', width: 160, render: dateTime },
                { title: '單號', dataIndex: 'permitNo', className: 'permit-no', width: 160 },
                {
                  title: '結果',
                  dataIndex: 'result',
                  width: 80,
                  render: (r: Inspection['result']) => <StatusTag status={r === 'EXITED' ? 'EXITED' : 'RETURNED'} />,
                },
                { title: '方式', dataIndex: 'method', width: 70, render: (m: string) => (m === 'SCAN' ? '掃描' : '輸入') },
                { title: '警衛', dataIndex: 'guardName', width: 80 },
              ]}
            />
          </Panel>
        </Col>
      </Row>
      {reason.node}
    </>
  )
}
