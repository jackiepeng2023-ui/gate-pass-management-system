import { App, Button, Form, Input, InputNumber, Spin, Switch } from 'antd'
import { useEffect, useState } from 'react'
import { api, errorMessage } from '../api'
import { PageHead, Panel, useLoad } from '../components/common'
import type { SettingEntry, SystemInfo } from '../types'

/**
 * 系統設定（限系統管理員）。
 * 需求規格書列為「待確認」的業務規則都可以在這裡調整，不必修改程式；每次異動都會留下稽核紀錄。
 */
export default function AdminSettingsPage() {
  const { message } = App.useApp()
  const [form] = Form.useForm<Record<string, string | number | boolean>>()
  const settings = useLoad(() => api.get<SettingEntry[]>('/api/admin/settings'), [])
  const system = useLoad(() => api.get<SystemInfo>('/api/admin/system'), [])
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    if (settings.data) {
      const values: Record<string, string | number | boolean> = {}
      for (const s of settings.data) {
        values[s.key] = s.type === 'INT' ? Number(s.value) : s.type === 'BOOL' ? s.value === 'true' : s.value
      }
      form.setFieldsValue(values)
    }
  }, [settings.data, form])

  const save = async () => {
    // 欄位名稱含「.」，以巢狀結構取回後還原成原本的鍵
    const raw = form.getFieldsValue(true) as Record<string, unknown>
    const changes: Record<string, string> = {}
    for (const s of settings.data ?? []) {
      const v = raw[s.key]
      const text = v === undefined || v === null ? '' : String(v)
      if (text !== s.value) {
        changes[s.key] = text
      }
    }
    if (Object.keys(changes).length === 0) {
      message.info('沒有變更')
      return
    }
    setBusy(true)
    try {
      const updated = await api.put<SettingEntry[]>('/api/admin/settings', changes)
      settings.setData(updated)
      message.success('設定已儲存，立即生效')
    } catch (e) {
      message.error(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  const s = system.data

  return (
    <>
      <PageHead title="系統設定" desc="調整業務規則。設定立即生效，只影響之後的動作；已核准的放行單維持原本的有效期限。" />
      <Spin spinning={settings.loading}>
        <Panel title="業務規則">
          <Form form={form} layout="vertical" style={{ maxWidth: 640 }}>
            {(settings.data ?? []).map((e) => (
              <Form.Item
                key={e.key}
                name={[e.key]}
                label={e.label}
                extra={`${e.help}（預設值：${e.type === 'BOOL' ? (e.defaultValue === 'true' ? '開啟' : '關閉') : e.defaultValue}）`}
                valuePropName={e.type === 'BOOL' ? 'checked' : 'value'}
              >
                {e.type === 'BOOL' ? (
                  <Switch checkedChildren="開啟" unCheckedChildren="關閉" />
                ) : e.type === 'INT' ? (
                  <InputNumber precision={0} style={{ width: 160 }} />
                ) : e.type === 'LIST' ? (
                  <Input.TextArea autoSize={{ minRows: 2, maxRows: 6 }} maxLength={500} />
                ) : (
                  <Input style={{ maxWidth: 360 }} />
                )}
              </Form.Item>
            ))}
            <Button type="primary" loading={busy} onClick={save}>
              儲存設定
            </Button>
          </Form>
        </Panel>
      </Spin>

      <div style={{ height: 20 }} />
      <Panel title="系統環境" hint="以下項目由部署時的環境變數決定，需由系統維運人員調整。">
        {s && (
          <dl className="kv">
            <dt>帳號來源</dt>
            <dd>{s.accountSource}</dd>
            <dt>登入鎖定</dt>
            <dd>
              連續錯誤超過 {s.lockMaxFailures} 次，鎖定 {s.lockHours} 小時
              {s.directoryManaged ? '' : '（實際以 ERP 的鎖定機制為準）'}
            </dd>
            <dt>寄信功能</dt>
            <dd>{s.mailEnabled ? `已啟用，寄件人 ${s.mailFrom}` : '未啟用（通知只記錄、不寄出）'}</dd>
            <dt>每週逾期彙整</dt>
            <dd>
              排程 <code>{s.weeklyDigestCron}</code>（秒 分 時 日 月 週；預設每週一 08:00）
            </dd>
            <dt>業務時區</dt>
            <dd>{s.timezone}</dd>
          </dl>
        )}
      </Panel>
    </>
  )
}
