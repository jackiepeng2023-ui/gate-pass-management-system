import {
  ArrowLeftOutlined,
  CheckOutlined,
  CopyOutlined,
  DownloadOutlined,
  EditOutlined,
  PaperClipOutlined,
  PrinterOutlined,
  RollbackOutlined,
  StopOutlined,
  SwapOutlined,
} from '@ant-design/icons'
import { Alert, App, Button, Col, Form, Modal, Row, Select, Space, Spin } from 'antd'
import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, errorMessage } from '../api'
import { useAuth, useMeta } from '../auth'
import { PageHead, Panel, Trail, useLoad, useReasonPrompt, validated } from '../components/common'
import PermitSlip from '../components/PermitSlip'
import { dateTime, fileSize, validUntil } from '../format'
import type { Approver, Detail } from '../types'

export default function PermitDetailPage() {
  const { id } = useParams()
  const meta = useMeta()
  const { refreshBadges } = useAuth()
  const navigate = useNavigate()
  const { message, modal } = App.useApp()
  const reason = useReasonPrompt()
  const { data, loading, error, setData, reload } = useLoad(() => api.get<Detail>(`/api/permits/${id}`), [id])
  const [busy, setBusy] = useState(false)
  const [reassignOpen, setReassignOpen] = useState(false)
  const [approvers, setApprovers] = useState<Approver[]>([])
  const [reassignForm] = Form.useForm<{ approverEmpNo: string }>()

  useEffect(() => {
    if (reassignOpen) {
      api
        .get<Approver[]>('/api/approvers')
        .then(setApprovers)
        .catch(() => undefined)
    }
  }, [reassignOpen])

  if (error) {
    return (
      <div className="panel">
        <div className="empty-note">
          <strong>{error}</strong>
          這張單可能不存在，或不在您可以查看的範圍內。
          <div style={{ marginTop: 16 }}>
            <Button onClick={() => navigate(-1)}>回上一頁</Button>
          </div>
        </div>
      </div>
    )
  }
  if (!data) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: 240 }}>
        <Spin />
      </div>
    )
  }

  const p = data.permit
  const can = (a: string) => data.actions.includes(a)
  const paper = p.source === 'PAPER'

  /** 執行一個動作；單據已被別人更新時（409）重新載入最新內容。 */
  const act = async (fn: () => Promise<Detail>, done: string, quiet = false) => {
    setBusy(true)
    try {
      setData(await fn())
      message.success(done)
      refreshBadges()
    } catch (e) {
      // quiet：錯誤交給呼叫端的對話框顯示（例如原因欄位的檢核訊息），這裡不重複提示
      if (!quiet) {
        message.error(errorMessage(e))
      }
      if (!(e instanceof ApiError) || e.status !== 422) {
        reload()
      }
      throw e
    } finally {
      setBusy(false)
    }
  }

  const approve = () =>
    modal.confirm({
      title: paper ? '審核通過並留存這張紙本補登單？' : '核准這張放行單？',
      content: paper
        ? '請確認掃描附件與補登內容一致。'
        : `核准後 ${meta.validityDays} 個日曆天內有效，警衛才查得到這張單。`,
      okText: paper ? '審核通過' : '核准',
      cancelText: '取消',
      onOk: () =>
        act(() => api.post<Detail>(`/api/permits/${p.id}/approve`, { version: p.version }), paper ? '已審核留存' : '已核准').catch(
          () => undefined,
        ),
    })

  const returnIt = () =>
    reason.open({
      title: '退回給經辦',
      label: '退回原因',
      placeholder: '請寫明需要修改的地方，經辦會依此修改後重新送審',
      okText: '退回',
      danger: true,
      onSubmit: (r) => act(() => api.post<Detail>(`/api/permits/${p.id}/return`, { reason: r, version: p.version }), '已退回', true),
    })

  const cancel = () => {
    const approved = p.status === 'APPROVED'
    reason.open({
      title: approved ? '作廢這張已核准的放行單' : '撤回這張放行單',
      label: approved ? '作廢原因' : '撤回原因（選填）',
      okText: approved ? '作廢' : '撤回',
      required: approved,
      danger: true,
      onSubmit: (r) =>
        act(() => api.post<Detail>(`/api/permits/${p.id}/cancel`, { reason: r, version: p.version }), approved ? '已作廢' : '已撤回', true),
    })
  }

  const reassign = async () => {
    const v = await validated(reassignForm)
    if (!v) {
      return
    }
    await act(
      () => api.post<Detail>(`/api/permits/${p.id}/reassign`, { approverEmpNo: v.approverEmpNo, version: p.version }),
      '已改派核准主管',
    )
      .then(() => setReassignOpen(false))
      .catch(() => undefined)
  }

  return (
    <Spin spinning={loading || busy}>
      <PageHead
        title={paper ? '紙本補登單' : '放行單'}
        desc={
          <Button type="link" icon={<ArrowLeftOutlined />} onClick={() => navigate(-1)} style={{ padding: 0 }}>
            回上一頁
          </Button>
        }
        extra={
          <Space wrap>
            {can('PDF') && (
              <>
                <Button icon={<PrinterOutlined />} href={`/api/permits/${p.id}/pdf`} target="_blank" rel="noopener">
                  開啟 PDF 列印
                </Button>
                <Button icon={<DownloadOutlined />} href={`/api/permits/${p.id}/pdf?download=true`}>
                  下載 PDF
                </Button>
              </>
            )}
            {can('COPY') && (
              <Button icon={<CopyOutlined />} onClick={() => navigate(`/permits/new?copy=${p.id}`)}>
                複製成新單
              </Button>
            )}
            {can('REASSIGN') && (
              <Button icon={<SwapOutlined />} onClick={() => setReassignOpen(true)}>
                改派核准主管
              </Button>
            )}
            {can('EDIT') && (
              <Button
                type="primary"
                icon={<EditOutlined />}
                onClick={() => navigate(paper ? `/paper/${p.id}/edit` : `/permits/${p.id}/edit`)}
              >
                修改重送
              </Button>
            )}
            {can('CANCEL') && (
              <Button danger icon={<StopOutlined />} onClick={cancel}>
                {p.status === 'APPROVED' ? '作廢' : '撤回'}
              </Button>
            )}
            {can('RETURN') && (
              <Button danger icon={<RollbackOutlined />} onClick={returnIt}>
                退回
              </Button>
            )}
            {can('APPROVE') && (
              <Button type="primary" icon={<CheckOutlined />} onClick={approve}>
                {paper ? '審核通過' : '核准'}
              </Button>
            )}
          </Space>
        }
      />

      {p.status === 'RETURNED' && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={`${p.returnedByRole === 'GUARD' ? '警衛' : '主管'}於 ${dateTime(p.returnedAt)} 退回`}
          description={`原因：${p.returnReason ?? ''}`}
        />
      )}
      {p.status === 'APPROVED' && !paper && (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 16 }}
          title={`已核准，請列印放行單貼在貨品上。有效至 ${validUntil(p.expiresAt)}，逾期自動失效。`}
        />
      )}
      {p.status === 'EXPIRED' && (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 16 }}
          title={`核准後超過有效期限（${validUntil(p.expiresAt)}）仍未出廠，已自動失效。`}
          description={can('EDIT') ? '如仍需出廠，可按「修改重送」沿用原單重新送審。' : undefined}
        />
      )}
      {p.status === 'CANCELLED' && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          title={`已於 ${dateTime(p.cancelledAt)} 撤回／作廢${p.cancelReason ? `，原因：${p.cancelReason}` : ''}`}
        />
      )}

      <Row gutter={[20, 20]}>
        <Col xs={24} xl={16}>
          <PermitSlip permit={p} companyName={meta.companyName} recipientTypeLabel={data.recipientTypeLabel} />

          {data.attachments.length > 0 && (
            <div style={{ marginTop: 20 }}>
              <Panel title="紙本單據掃描附件" hint="系統保存原檔與 SHA-256 雜湊值，可核對檔案未被更動。">
                {data.attachments.map((a) => (
                  <div key={a.id} style={{ marginBottom: 16 }}>
                    <div style={{ marginBottom: 8 }}>
                      <PaperClipOutlined />{' '}
                      <a href={`/api/attachments/${a.id}`} target="_blank" rel="noopener">
                        {a.filename}
                      </a>
                      <span className="muted">　{fileSize(a.sizeBytes)}　上傳 {dateTime(a.uploadedAt)}</span>
                      <div className="muted" style={{ fontSize: 12, overflowWrap: 'anywhere' }}>
                        SHA-256　{a.sha256}
                      </div>
                    </div>
                    {a.contentType.startsWith('image/') && (
                      <img className="attach-preview" src={`/api/attachments/${a.id}`} alt={`附件 ${a.filename}`} />
                    )}
                  </div>
                ))}
              </Panel>
            </div>
          )}
        </Col>
        <Col xs={24} xl={8}>
          <Panel title="簽核歷程" hint="時間為伺服器時間；紀錄唯讀，不可修改。">
            <Trail events={data.events} />
          </Panel>
          {paper && p.status === 'EXITED' && (
            <div style={{ marginTop: 20 }}>
              <Panel title="警衛查詢">
                警衛可用系統單號 <span className="permit-no">{p.permitNo}</span> 或紙本單號{' '}
                <span className="permit-no">{p.paperSerial}</span> 查詢這筆補登紀錄。
              </Panel>
            </div>
          )}
          <div style={{ marginTop: 12 }}>
            <Link to="/history">回歷史查詢</Link>
          </div>
        </Col>
      </Row>

      {reason.node}

      <Modal
        open={reassignOpen}
        title="改派核准主管"
        okText="改派"
        cancelText="取消"
        confirmLoading={busy}
        onOk={reassign}
        onCancel={() => setReassignOpen(false)}
        destroyOnHidden
      >
        <p className="muted" style={{ marginTop: 0 }}>
          目前指定：{p.approverName}。改派後由新的主管簽核，原主管不能再簽這張單。
        </p>
        <Form form={reassignForm} layout="vertical" preserve={false}>
          <Form.Item name="approverEmpNo" label="新的核准主管" rules={[{ required: true, message: '請選擇核准主管' }]}>
            <Select
              placeholder="請選擇"
              options={approvers
                .filter((a) => a.empNo !== p.approverEmpNo)
                .map((a) => ({ value: a.empNo, label: `${a.name}（${a.managerLevelLabel}${a.title ? `・${a.title}` : ''}）` }))}
              notFoundContent="沒有其他可指定的主管"
            />
          </Form.Item>
        </Form>
      </Modal>
    </Spin>
  )
}
