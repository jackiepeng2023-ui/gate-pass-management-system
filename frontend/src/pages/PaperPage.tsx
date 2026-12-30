import { InboxOutlined } from '@ant-design/icons'
import { Alert, App, Button, Col, DatePicker, Form, Input, Row, Select, Space, Spin, Table, Tabs, Upload } from 'antd'
import type { UploadFile } from 'antd'
import dayjs from 'dayjs'
import type { Dayjs } from 'dayjs'
import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useAuth, useMe, useMeta } from '../auth'
import { applyFieldErrors, PageHead, Panel, PermitNoLink, StatusTag, useLoad } from '../components/common'
import { ApproverSelect, EMPTY_ITEM, ItemsEditor, RecipientFields } from '../components/PermitFields'
import type { ItemValue } from '../components/PermitFields'
import { addDays, dateTimeMinute, today } from '../format'
import type { Approver, Department, Detail, Page, Summary } from '../types'

interface PaperValues {
  paperSerial: string
  paperExitDate: Dayjs
  lateReason?: string
  deptCode: string
  recipientType: string
  recipientName: string
  recipientPhone?: string
  purpose?: string
  remark?: string
  approverEmpNo?: string
  items: ItemValue[]
}

const MAX_FILE = 10 * 1024 * 1024

function PaperForm({ editId, onDone }: { editId?: string; onDone: (id: number) => void }) {
  const me = useMe()
  const meta = useMeta()
  const { has } = useAuth()
  const { message } = App.useApp()
  const [form] = Form.useForm<PaperValues>()
  const [departments, setDepartments] = useState<Department[]>([])
  const [approvers, setApprovers] = useState<Approver[]>([])
  const [files, setFiles] = useState<UploadFile[]>([])
  const [busy, setBusy] = useState(false)
  const [loading, setLoading] = useState(true)
  const [original, setOriginal] = useState<Detail | null>(null)
  const deptCode = Form.useWatch('deptCode', form)
  const exitDate = Form.useWatch('paperExitDate', form)
  const t = today()
  const late = !!exitDate && exitDate.format('YYYY-MM-DD') < addDays(t, -meta.paperDeadlineDays)
  const canPickDept = has('GA', 'ADMIN')

  useEffect(() => {
    let cancelled = false
    const load = async () => {
      setLoading(true)
      try {
        const depts = await api.get<Department[]>('/api/departments')
        if (cancelled) {
          return
        }
        setDepartments(depts)
        if (editId) {
          const d = await api.get<Detail>(`/api/permits/${editId}`)
          if (cancelled) {
            return
          }
          setOriginal(d)
          const p = d.permit
          form.setFieldsValue({
            paperSerial: p.paperSerial ?? '',
            paperExitDate: dayjs(p.paperExitDate ?? t),
            lateReason: p.lateReason ?? '',
            deptCode: p.deptCode,
            recipientType: p.recipientType,
            recipientName: p.recipientName,
            recipientPhone: p.recipientPhone ?? '',
            purpose: p.purpose ?? '',
            remark: p.remark ?? '',
            approverEmpNo: p.approverEmpNo,
            items: p.items.map((i) => ({ name: i.name, spec: i.spec ?? '', quantity: i.quantity, unit: i.unit, remark: i.remark ?? '' })),
          })
        } else {
          form.setFieldsValue({
            paperExitDate: dayjs(t),
            deptCode: me.deptCode ?? undefined,
            items: [{ ...EMPTY_ITEM }],
          })
        }
      } catch (e) {
        if (!cancelled) {
          message.error(errorMessage(e))
        }
      } finally {
        if (!cancelled) {
          setLoading(false)
        }
      }
    }
    load()
    return () => {
      cancelled = true
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [editId])

  // 申請單位改變時，重新載入該單位可指定的主管
  useEffect(() => {
    if (!deptCode) {
      setApprovers([])
      return
    }
    let cancelled = false
    api
      .get<Approver[]>('/api/approvers', { deptCode })
      .then((list) => {
        if (cancelled) {
          return
        }
        setApprovers(list)
        const current = form.getFieldValue('approverEmpNo')
        if (current && !list.some((a) => a.empNo === current)) {
          form.setFieldValue('approverEmpNo', undefined)
        }
      })
      .catch(() => undefined)
    return () => {
      cancelled = true
    }
  }, [deptCode, form])

  const submit = async (v: PaperValues) => {
    if (!editId && files.length === 0) {
      message.error('請上傳紙本放行單的掃描檔或照片')
      return
    }
    const data = {
      paperSerial: v.paperSerial.trim(),
      paperExitDate: v.paperExitDate.format('YYYY-MM-DD'),
      lateReason: v.lateReason ?? '',
      deptCode: v.deptCode,
      recipientType: v.recipientType,
      recipientName: v.recipientName,
      recipientPhone: v.recipientPhone ?? '',
      purpose: v.purpose ?? '',
      remark: v.remark ?? '',
      approverEmpNo: v.approverEmpNo,
      items: v.items,
      version: original?.permit.version,
    }
    const body = new FormData()
    body.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }), 'data.json')
    for (const f of files) {
      body.append('files', f.originFileObj as Blob, f.name)
    }
    setBusy(true)
    try {
      const res = editId ? await api.put<Detail>(`/api/paper/${editId}`, body) : await api.post<Detail>('/api/paper', body)
      message.success(`已送出補登 ${res.permit.permitNo}，等待 ${res.permit.approverName} 審核`)
      onDone(res.permit.id)
    } catch (e) {
      applyFieldErrors(form, e)
      message.error(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Spin spinning={loading}>
      {original?.permit.status === 'RETURNED' && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={`主管退回原因：${original.permit.returnReason ?? ''}`}
        />
      )}
      <Form<PaperValues> form={form} layout="vertical" onFinish={submit} scrollToFirstError={{ block: 'center' }}>
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item
              name="paperSerial"
              label="紙本單號"
              extra="紙本三聯單上印的實體單號。同一張紙本單只能補登一次。"
              rules={[
                { required: true, whitespace: true, message: '請填寫紙本單號' },
                { pattern: /^[A-Za-z0-9\-_/]+$/, message: '只能包含英數字與 - _ /' },
                { max: 50, message: '最多 50 個字元' },
              ]}
            >
              <Input maxLength={50} placeholder="例如：P-2026-0001" />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="paperExitDate" label="實際出廠日期" rules={[{ required: true, message: '請選擇出廠日期' }]}>
              <DatePicker
                style={{ width: '100%' }}
                allowClear={false}
                disabledDate={(d) => d.format('YYYY-MM-DD') > t}
              />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="deptCode" label="申請單位" rules={[{ required: true, message: '請選擇申請單位' }]}>
              <Select
                disabled={!canPickDept}
                options={departments.map((d) => ({ value: d.code, label: d.name }))}
                placeholder="請選擇"
              />
            </Form.Item>
          </Col>
        </Row>
        {late && (
          <Form.Item
            name="lateReason"
            label="逾期補登原因"
            extra={`出廠日期已超過補登時限（${meta.paperDeadlineDays} 天），請說明原因。`}
            rules={[
              { required: true, whitespace: true, message: '請填寫逾期補登原因' },
              { max: 500, message: '最多 500 個字' },
            ]}
          >
            <Input maxLength={500} />
          </Form.Item>
        )}
        <RecipientFields />

        <h3 style={{ fontSize: 15, margin: '4px 0 12px' }}>貨品明細</h3>
        <ItemsEditor />

        <Row gutter={16} style={{ marginTop: 20 }}>
          <Col xs={24} md={12}>
            <ApproverSelect approvers={approvers} label="審核主管" />
          </Col>
        </Row>

        <Form.Item
          label="紙本單據掃描檔"
          required={!editId}
          extra={
            editId
              ? `已有 ${original?.attachments.length ?? 0} 個附件。不重新上傳就沿用原附件；重新上傳會取代全部原附件。`
              : 'PDF、JPG 或 PNG，單檔 10 MB 以內，最多 5 個檔案。請確認簽名與數量清楚可辨。'
          }
        >
          <Upload.Dragger
            multiple
            maxCount={5}
            accept=".pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png"
            fileList={files}
            beforeUpload={(file) => {
              if (file.size > MAX_FILE) {
                message.error(`「${file.name}」超過 10 MB`)
                return Upload.LIST_IGNORE
              }
              return false // 不立即上傳，隨表單一起送出
            }}
            onChange={({ fileList }) => setFiles(fileList.slice(-5))}
          >
            <p className="ant-upload-drag-icon">
              <InboxOutlined />
            </p>
            <p className="ant-upload-text">把檔案拖到這裡，或點一下選擇檔案</p>
          </Upload.Dragger>
        </Form.Item>

        <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
          <Space>
            {editId && (
              <Link to={`/permits/${editId}`}>
                <Button>取消</Button>
              </Link>
            )}
            <Button type="primary" htmlType="submit" loading={busy}>
              {editId ? '重新送審' : '送出補登'}
            </Button>
          </Space>
        </div>
      </Form>
    </Spin>
  )
}

/** 例外紙本補登（FR-10）。 */
export default function PaperPage() {
  const { id } = useParams()
  const me = useMe()
  const { has } = useAuth()
  const navigate = useNavigate()
  const [tab, setTab] = useState<'list' | 'new'>('list')
  const [page, setPage] = useState(1)
  const list = useLoad(() => api.get<Page<Summary>>('/api/paper', { page, size: 20 }), [page])
  const canCreate = me.canPaperBackfill

  if (id) {
    return (
      <>
        <PageHead title="修改紙本補登" desc="修改後重新送審，系統單號不變。" />
        <Panel>
          <PaperForm editId={id} onDone={(pid) => navigate(`/permits/${pid}`, { replace: true })} />
        </Panel>
      </>
    )
  }

  return (
    <>
      <PageHead
        title="紙本補登"
        desc="網路或系統異常時，依原本的紙本流程簽核放行；系統恢復後在這裡補登實體單號、出廠日期並上傳掃描檔，送單位主管審核後留存。留存後警衛也能查詢。"
      />
      {!canCreate && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          title={
            has('GA', 'ADMIN')
              ? '您可以查看所有補登紀錄。若要自己補登，請先在「授權管理」替自己的帳號開啟紙本補登授權。'
              : '您沒有紙本補登的授權。'
          }
        />
      )}
      <Panel flush>
        <Tabs
          activeKey={tab}
          onChange={(k) => setTab(k as 'list' | 'new')}
          tabBarStyle={{ padding: '0 20px', marginBottom: 0 }}
          items={[
            { key: 'list', label: '補登紀錄' },
            ...(canCreate ? [{ key: 'new', label: '新增紙本補登' }] : []),
          ]}
        />
        {tab === 'new' ? (
          <div style={{ padding: 20 }}>
            <PaperForm onDone={(pid) => navigate(`/permits/${pid}`)} />
          </div>
        ) : (
          <Table<Summary>
            rowKey="id"
            loading={list.loading}
            dataSource={list.data?.items ?? []}
            scroll={{ x: 1000 }}
            pagination={{
              current: page,
              pageSize: 20,
              total: list.data?.total ?? 0,
              onChange: setPage,
              hideOnSinglePage: true,
              showTotal: (n) => `共 ${n} 筆`,
            }}
            locale={{
              emptyText: (
                <div className="empty-note">
                  <strong>沒有紙本補登紀錄</strong>
                  系統異常期間以紙本放行的單據，請在「新增紙本補登」補登。
                </div>
              ),
            }}
            columns={[
              { title: '系統單號', dataIndex: 'permitNo', width: 170, render: (_, r) => <PermitNoLink row={{ ...r, source: 'ONLINE' }} /> },
              { title: '紙本單號', dataIndex: 'paperSerial', className: 'permit-no', width: 150 },
              { title: '出廠日期', dataIndex: 'paperExitDate', className: 'num nowrap', width: 110 },
              { title: '申請單位', dataIndex: 'deptName', width: 100 },
              { title: '攜出對象', dataIndex: 'recipientName', ellipsis: true },
              { title: '貨品', dataIndex: 'itemNames', ellipsis: true },
              { title: '審核主管', dataIndex: 'approverName', width: 96 },
              { title: '補登時間', dataIndex: 'submittedAt', className: 'num nowrap', width: 150, render: dateTimeMinute },
              {
                title: '狀態',
                dataIndex: 'status',
                width: 116,
                render: (s: Summary['status']) =>
                  s === 'EXITED' ? (
                    <span className="status" data-s="EXITED">
                      已留存
                    </span>
                  ) : (
                    <StatusTag status={s} />
                  ),
              },
            ]}
          />
        )}
      </Panel>
    </>
  )
}
