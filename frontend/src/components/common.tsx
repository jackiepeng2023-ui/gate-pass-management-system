import { App, Form, Input, Modal } from 'antd'
import type { FormInstance } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { Link } from 'react-router-dom'
import { ApiError, errorMessage } from '../api'
import { dateTime } from '../format'
import type { AuditEvent, Status, Summary } from '../types'

const STATUS_LABEL: Record<Status, string> = {
  PENDING: '待簽核',
  APPROVED: '已核准',
  RETURNED: '退回',
  EXITED: '已出廠',
  CANCELLED: '撤回／作廢',
  EXPIRED: '逾期失效',
}

export function statusLabel(s: Status): string {
  return STATUS_LABEL[s]
}

export function StatusTag({ status }: { status: Status }) {
  return (
    <span className="status" data-s={status}>
      {STATUS_LABEL[status]}
    </span>
  )
}

export function PermitNoLink({ row }: { row: Pick<Summary, 'id' | 'permitNo' | 'source'> }) {
  return (
    <>
      <Link className="permit-no" to={`/permits/${row.id}`}>
        {row.permitNo}
      </Link>
      {row.source === 'PAPER' && <span className="tag-paper">紙本補登</span>}
    </>
  )
}

export function PageHead({ title, desc, extra }: { title: string; desc?: ReactNode; extra?: ReactNode }) {
  return (
    <div className="page-head">
      <div>
        <h1>{title}</h1>
        {desc && <p>{desc}</p>}
      </div>
      {extra && <div>{extra}</div>}
    </div>
  )
}

export function Panel({
  title,
  hint,
  extra,
  flush,
  children,
}: {
  title?: ReactNode
  hint?: ReactNode
  extra?: ReactNode
  flush?: boolean
  children: ReactNode
}) {
  return (
    <section className="panel">
      {(title || extra) && (
        <div className="panel-head">
          <div>
            {title && <h2>{title}</h2>}
            {hint && <div className="hint">{hint}</div>}
          </div>
          {extra}
        </div>
      )}
      <div className={flush ? 'panel-body flush' : 'panel-body'}>{children}</div>
    </section>
  )
}

/** 簽核歷程（FR-09）：誰、什麼身分、做了什麼、伺服器時間（精確到秒）。 */
export function Trail({ events }: { events: AuditEvent[] }) {
  if (events.length === 0) {
    return <div className="muted">尚無紀錄</div>
  }
  return (
    <ol className="trail">
      {events.map((e) => (
        <li key={e.id}>
          <div className="what">{e.actionLabel}</div>
          <div className="meta">
            <span>{dateTime(e.occurredAt)}</span>
            <span>
              {e.actorName}
              {e.actorEmpNo !== 'SYSTEM' && `（${e.actorEmpNo}）`}
            </span>
            <span>{e.actorRole}</span>
          </div>
          {Object.keys(e.detail).length > 0 && (
            <dl>
              {Object.entries(e.detail).map(([k, v]) => (
                <div key={k} style={{ display: 'contents' }}>
                  <dt>{k}</dt>
                  <dd>{String(v)}</dd>
                </div>
              ))}
            </dl>
          )}
        </li>
      ))}
    </ol>
  )
}

/**
 * 驗證對話框裡的表單。未通過時回傳 null：錯誤訊息已顯示在欄位旁，呼叫端直接結束即可。
 * （validateFields 未通過時會拋出例外；在對話框的確定按鈕上不處理的話，會變成未處理的例外。）
 */
export async function validated<T>(form: FormInstance<T>): Promise<T | null> {
  try {
    return await form.validateFields()
  } catch {
    return null
  }
}

/** 把後端回傳的欄位錯誤（例如 items[0].name）標到表單對應的欄位上。 */
export function applyFieldErrors(form: FormInstance, e: unknown): boolean {
  if (!(e instanceof ApiError) || Object.keys(e.fields).length === 0) {
    return false
  }
  const fields = Object.entries(e.fields)
    .filter(([k]) => k !== '_')
    .map(([k, msg]) => ({
      name: k
        .split(/[.[\]]+/)
        .filter(Boolean)
        .map((p) => (/^\d+$/.test(p) ? Number(p) : p)),
      errors: [msg],
    }))
  form.setFields(fields)
  if (fields.length > 0) {
    form.scrollToField(fields[0].name, { block: 'center' })
  }
  return fields.length > 0
}

/** 載入資料的共用寫法：回傳資料、載入中、錯誤訊息與重新載入函式。 */
export function useLoad<T>(loader: () => Promise<T>, deps: unknown[]) {
  const [data, setData] = useState<T | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const seq = useRef(0)

  const reload = useCallback(() => {
    const current = ++seq.current
    setLoading(true)
    loader()
      .then((d) => {
        if (current === seq.current) {
          setData(d)
          setError(null)
        }
      })
      .catch((e) => {
        if (current === seq.current) {
          setError(errorMessage(e))
        }
      })
      .finally(() => {
        if (current === seq.current) {
          setLoading(false)
        }
      })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps)

  useEffect(() => {
    reload()
  }, [reload])

  return { data, loading, error, reload, setData }
}

interface ReasonPromptOptions {
  title: string
  label: string
  placeholder?: string
  okText: string
  required?: boolean
  danger?: boolean
  onSubmit: (reason: string) => Promise<void>
}

/** 需要填寫原因的動作（退回、撤回、作廢）共用的對話框。 */
export function useReasonPrompt() {
  const { message } = App.useApp()
  const [options, setOptions] = useState<ReasonPromptOptions | null>(null)
  const [busy, setBusy] = useState(false)
  const [form] = Form.useForm<{ reason: string }>()

  const open = useCallback(
    (o: ReasonPromptOptions) => {
      form.resetFields()
      setOptions(o)
    },
    [form],
  )

  const submit = async () => {
    if (!options) {
      return
    }
    const v = await validated(form)
    if (!v) {
      return
    }
    const reason = v.reason
    setBusy(true)
    try {
      await options.onSubmit((reason ?? '').trim())
      setOptions(null)
    } catch (e) {
      if (!applyFieldErrors(form, e)) {
        message.error(errorMessage(e))
      }
    } finally {
      setBusy(false)
    }
  }

  const node = (
    <Modal
      open={!!options}
      title={options?.title}
      okText={options?.okText}
      cancelText="取消"
      okButtonProps={{ danger: options?.danger }}
      confirmLoading={busy}
      onOk={submit}
      onCancel={() => setOptions(null)}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item
          name="reason"
          label={options?.label}
          rules={
            options?.required === false
              ? [{ max: 500, message: '最多 500 個字' }]
              : [
                  { required: true, whitespace: true, message: `請填寫${options?.label ?? '原因'}` },
                  { min: 2, message: '請至少寫 2 個字' },
                  { max: 500, message: '最多 500 個字' },
                ]
          }
        >
          <Input.TextArea rows={3} maxLength={500} showCount placeholder={options?.placeholder} autoFocus />
        </Form.Item>
      </Form>
    </Modal>
  )

  return { open, node }
}
