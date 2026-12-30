import { Alert, App, Button, Checkbox, Col, DatePicker, Form, Input, Modal, Row, Space, Spin } from 'antd'
import dayjs from 'dayjs'
import type { Dayjs } from 'dayjs'
import { useEffect, useState } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { api, errorMessage } from '../api'
import { useMe, useMeta } from '../auth'
import { applyFieldErrors, PageHead, Panel, validated } from '../components/common'
import { ApproverSelect, EMPTY_ITEM, ItemsEditor, RecipientFields } from '../components/PermitFields'
import type { ItemValue } from '../components/PermitFields'
import { addDays, today, validUntil } from '../format'
import type { Approver, Detail, Draft, DraftPayload } from '../types'

interface FormValues {
  expectedExitDate: Dayjs
  recipientType: string
  recipientName: string
  recipientPhone?: string
  purpose?: string
  remark?: string
  approverEmpNo?: string
  items: ItemValue[]
}

function toPayload(v: FormValues): DraftPayload {
  return {
    expectedExitDate: v.expectedExitDate ? v.expectedExitDate.format('YYYY-MM-DD') : undefined,
    recipientType: v.recipientType,
    recipientName: v.recipientName,
    recipientPhone: v.recipientPhone ?? '',
    purpose: v.purpose ?? '',
    remark: v.remark ?? '',
    approverEmpNo: v.approverEmpNo,
    items: (v.items ?? []).map((i) => ({
      name: i.name ?? '',
      spec: i.spec ?? '',
      quantity: i.quantity ?? undefined,
      unit: i.unit ?? '',
      remark: i.remark ?? '',
    })),
  }
}

function fromPayload(p: DraftPayload, keepDate: boolean): Partial<FormValues> {
  const t = today()
  // 草稿或舊單上的日期若已過，改帶今天，避免送出時才被擋下
  const date = keepDate && p.expectedExitDate && p.expectedExitDate >= t ? p.expectedExitDate : t
  return {
    expectedExitDate: dayjs(date),
    recipientType: p.recipientType || undefined,
    recipientName: p.recipientName ?? '',
    recipientPhone: p.recipientPhone ?? '',
    purpose: p.purpose ?? '',
    remark: p.remark ?? '',
    approverEmpNo: p.approverEmpNo || undefined,
    items:
      p.items && p.items.length > 0
        ? p.items.map((i) => ({
            name: i.name ?? '',
            spec: i.spec ?? '',
            quantity: i.quantity ?? null,
            unit: i.unit || undefined,
            remark: i.remark ?? '',
          }))
        : [{ ...EMPTY_ITEM }],
  }
}

/**
 * 放行單填寫（FR-01、02、03、06）。
 * 三種進入方式共用同一個畫面：新增、由草稿帶入（?draft=）、複製舊單（?copy=）；
 * 以及退回或失效後的「修改原單重送」（/permits/:id/edit）。
 */
export default function PermitEditPage() {
  const { id } = useParams()
  const [search] = useSearchParams()
  const draftId = search.get('draft')
  const copyId = search.get('copy')
  const editing = !!id
  const me = useMe()
  const meta = useMeta()
  const navigate = useNavigate()
  const { message, modal } = App.useApp()
  const [form] = Form.useForm<FormValues>()
  const [approvers, setApprovers] = useState<Approver[]>([])
  const [loading, setLoading] = useState(true)
  const [busy, setBusy] = useState(false)
  const [original, setOriginal] = useState<Detail | null>(null)
  const [draft, setDraft] = useState<Draft | null>(null)
  const [draftModal, setDraftModal] = useState(false)
  const [draftForm] = Form.useForm<{ title: string; template: boolean }>()
  const [dirty, setDirty] = useState(false)

  useEffect(() => {
    let cancelled = false
    const load = async () => {
      setLoading(true)
      try {
        const list = await api.get<Approver[]>('/api/approvers')
        if (cancelled) {
          return
        }
        setApprovers(list)
        const valid = (empNo?: string | null) => (empNo && list.some((a) => a.empNo === empNo) ? empNo : undefined)

        if (editing) {
          const d = await api.get<Detail>(`/api/permits/${id}`)
          if (cancelled) {
            return
          }
          if (!d.actions.includes('EDIT')) {
            message.warning(`這張單目前是「${d.statusLabel}」，不能修改`)
            navigate(`/permits/${id}`, { replace: true })
            return
          }
          setOriginal(d)
          const values = fromPayload(d.permit, true)
          form.setFieldsValue({ ...values, approverEmpNo: valid(d.permit.approverEmpNo) })
        } else if (draftId) {
          const d = await api.get<Draft>(`/api/drafts/${draftId}`)
          if (cancelled) {
            return
          }
          setDraft(d)
          const values = fromPayload(d.payload, true)
          form.setFieldsValue({ ...values, approverEmpNo: valid(d.payload.approverEmpNo) })
        } else if (copyId) {
          const d = await api.get<Detail>(`/api/permits/${copyId}`)
          if (cancelled) {
            return
          }
          const values = fromPayload(d.permit, false)
          form.setFieldsValue({ ...values, approverEmpNo: valid(d.permit.approverEmpNo) })
        } else {
          form.setFieldsValue({
            expectedExitDate: dayjs(today()),
            items: [{ ...EMPTY_ITEM }],
            approverEmpNo: list.length === 1 ? list[0].empNo : undefined,
          })
        }
      } catch (e) {
        if (!cancelled) {
          message.error(errorMessage(e))
          navigate(editing ? `/permits/${id}` : '/dashboard', { replace: true })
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
  }, [id, draftId, copyId])

  // 填到一半關閉或重新整理分頁時，由瀏覽器提醒
  useEffect(() => {
    if (!dirty) {
      return
    }
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])

  const submit = async (v: FormValues) => {
    setBusy(true)
    try {
      const body = { ...toPayload(v), draftId: draft?.id, version: original?.permit.version }
      const res = editing
        ? await api.put<Detail>(`/api/permits/${id}`, body)
        : await api.post<Detail>('/api/permits', body)
      setDirty(false)
      message.success(`已送出，單號 ${res.permit.permitNo}，等待 ${res.permit.approverName} 簽核`)
      navigate(`/permits/${res.permit.id}`, { replace: true })
    } catch (e) {
      if (!applyFieldErrors(form, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  const openDraftModal = () => {
    const v = form.getFieldsValue(true) as FormValues
    const firstItem = v.items?.find((i) => i.name)?.name
    draftForm.setFieldsValue({
      title: draft?.title ?? [v.recipientName, firstItem].filter(Boolean).join('－').slice(0, 100),
      template: draft?.template ?? false,
    })
    setDraftModal(true)
  }

  const saveDraft = async () => {
    const d = await validated(draftForm)
    if (!d) {
      return
    }
    const payload = toPayload(form.getFieldsValue(true) as FormValues)
    setBusy(true)
    try {
      const body = { title: d.title.trim(), template: !!d.template, payload }
      const saved = draft
        ? await api.put<Draft>(`/api/drafts/${draft.id}`, body)
        : await api.post<Draft>('/api/drafts', body)
      setDraft(saved)
      setDirty(false)
      setDraftModal(false)
      message.success('草稿已儲存（尚未送審，不會產生單號）')
      navigate('/drafts')
    } catch (e) {
      if (!applyFieldErrors(draftForm, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  const cancel = () => {
    const leave = () => navigate(editing ? `/permits/${id}` : '/dashboard')
    if (!dirty) {
      leave()
      return
    }
    modal.confirm({
      title: '離開這個畫面？',
      content: '尚未儲存的內容不會保留。',
      okText: '離開',
      cancelText: '繼續填寫',
      onOk: leave,
    })
  }

  const t = today()
  const p = original?.permit

  return (
    <>
      <PageHead
        title={editing ? `修改放行單 ${p?.permitNo ?? ''}` : '新增放行單'}
        desc={
          editing
            ? '修改後重新送審，單號不變；必須重新經主管核准才能出廠。'
            : `送出後立即產生單號與條碼，並通知核准主管。核准後 ${meta.validityDays} 個日曆天內未出廠會自動失效。`
        }
      />

      {p?.status === 'RETURNED' && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={`${p.returnedByRole === 'GUARD' ? '警衛' : '主管'}退回原因：${p.returnReason ?? ''}`}
        />
      )}
      {p?.status === 'EXPIRED' && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          title={`這張單已於 ${validUntil(p.expiresAt)} 之後失效。修改後重新送審，需再次核准。`}
        />
      )}
      {draft && !editing && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          title={
            draft.template
              ? `已帶入常用範本「${draft.title}」。送出後範本會保留，可再次使用。`
              : `已帶入草稿「${draft.title}」。送出後這份草稿會自動刪除。`
          }
        />
      )}

      <Spin spinning={loading}>
        <Form<FormValues>
          form={form}
          layout="vertical"
          onFinish={submit}
          onValuesChange={() => setDirty(true)}
          scrollToFirstError={{ block: 'center' }}
        >
          <Panel title="基本資料">
            <Row gutter={16}>
              <Col xs={24} md={6}>
                <Form.Item label="申請人">
                  <Input value={`${me.name}（${me.empNo}）`} disabled />
                </Form.Item>
              </Col>
              <Col xs={24} md={6}>
                <Form.Item label="申請單位">
                  <Input value={p?.deptName ?? me.deptName ?? ''} disabled />
                </Form.Item>
              </Col>
              <Col xs={24} md={6}>
                <Form.Item label="申請日期">
                  <Input value={p?.applyDate ?? t} disabled />
                </Form.Item>
              </Col>
              <Col xs={24} md={6}>
                <Form.Item
                  name="expectedExitDate"
                  label="預計出廠日期"
                  rules={[{ required: true, message: '請選擇預計出廠日期' }]}
                >
                  <DatePicker
                    style={{ width: '100%' }}
                    allowClear={false}
                    disabledDate={(d) => {
                      const s = d.format('YYYY-MM-DD')
                      return s < t || s > addDays(t, meta.maxExpectedDays)
                    }}
                  />
                </Form.Item>
              </Col>
            </Row>
            <RecipientFields />
          </Panel>

          <Panel title="貨品明細" hint="警衛會依這份明細逐項核對，請與實際出廠的貨品一致。">
            <ItemsEditor />
          </Panel>

          <Panel title="指定主管">
            <Row gutter={16}>
              <Col xs={24} md={12}>
                <ApproverSelect approvers={approvers} loading={loading} />
              </Col>
            </Row>
          </Panel>

          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 20 }}>
            <Space wrap>
              <Button onClick={cancel}>取消</Button>
              {!editing && (
                <Button onClick={openDraftModal} disabled={busy}>
                  儲存草稿
                </Button>
              )}
              <Button type="primary" htmlType="submit" loading={busy}>
                {editing ? '重新送審' : '送出申請'}
              </Button>
            </Space>
          </div>
        </Form>
      </Spin>

      <Modal
        open={draftModal}
        title="儲存草稿"
        okText="儲存草稿"
        cancelText="取消"
        confirmLoading={busy}
        onOk={saveDraft}
        onCancel={() => setDraftModal(false)}
        destroyOnHidden
      >
        <p className="muted" style={{ marginTop: 0 }}>
          草稿不等於送審：不會產生單號，主管也不會收到。內容可以先不填完。
        </p>
        <Form form={draftForm} layout="vertical">
          <Form.Item
            name="title"
            label="草稿名稱"
            rules={[
              { required: true, whitespace: true, message: '請填寫草稿名稱' },
              { max: 100, message: '最多 100 個字' },
            ]}
          >
            <Input maxLength={100} placeholder="例如：大同物流每週出貨" />
          </Form.Item>
          <Form.Item name="template" valuePropName="checked" style={{ marginBottom: 0 }}>
            <Checkbox>設為常用範本（送出申請後保留，下次可直接套用）</Checkbox>
          </Form.Item>
        </Form>
      </Modal>
    </>
  )
}
