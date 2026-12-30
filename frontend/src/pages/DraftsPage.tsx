import { PlusOutlined } from '@ant-design/icons'
import { App, Button, Popconfirm, Space, Table } from 'antd'
import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { api, ApiError, errorMessage } from '../api'
import { PageHead, Panel, useLoad } from '../components/common'
import { dateTimeMinute, today, totalsByUnit } from '../format'
import type { Detail, Draft } from '../types'

/** 我的草稿（FR-01）：依常用的物品與對象建立草稿，日後套用即可快速填單。 */
export default function DraftsPage() {
  const navigate = useNavigate()
  const { message } = App.useApp()
  const { data, loading, reload } = useLoad(() => api.get<Draft[]>('/api/drafts'), [])
  const [busyId, setBusyId] = useState<number | null>(null)

  /** 內容完整的草稿可直接送出（預計出廠日期帶今天）；缺資料時帶到填寫畫面補齊。 */
  const send = async (d: Draft) => {
    setBusyId(d.id)
    try {
      const t = today()
      const date = d.payload.expectedExitDate && d.payload.expectedExitDate >= t ? d.payload.expectedExitDate : t
      const res = await api.post<Detail>('/api/permits', { ...d.payload, expectedExitDate: date, draftId: d.id })
      message.success(`已送出，單號 ${res.permit.permitNo}，等待 ${res.permit.approverName} 簽核`)
      navigate(`/permits/${res.permit.id}`)
    } catch (e) {
      if (e instanceof ApiError && (e.status === 422 || e.status === 400)) {
        message.info('草稿內容還不完整，請補齊後再送出')
        navigate(`/permits/new?draft=${d.id}`)
      } else {
        message.error(errorMessage(e))
      }
    } finally {
      setBusyId(null)
    }
  }

  const remove = async (d: Draft) => {
    try {
      await api.delete(`/api/drafts/${d.id}`)
      message.success('草稿已刪除')
      reload()
    } catch (e) {
      message.error(errorMessage(e))
    }
  }

  return (
    <>
      <PageHead
        title="我的草稿"
        desc="草稿不等於送審：不會產生單號，主管也不會收到。常用範本送出後會保留，可重複套用。"
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/permits/new')}>
            新增放行單
          </Button>
        }
      />
      <Panel flush>
        <Table<Draft>
          rowKey="id"
          loading={loading}
          dataSource={data ?? []}
          pagination={false}
          scroll={{ x: 900 }}
          locale={{
            emptyText: (
              <div className="empty-note">
                <strong>還沒有草稿</strong>
                在「新增放行單」填寫後按「儲存草稿」，就會出現在這裡。
              </div>
            ),
          }}
          columns={[
            {
              title: '草稿名稱',
              dataIndex: 'title',
              render: (t: string, d) => (
                <>
                  <strong>{t}</strong>
                  {d.template && <span className="tag-paper">常用範本</span>}
                </>
              ),
            },
            { title: '攜出對象', render: (_, d) => d.payload.recipientName || <span className="muted">未填</span>, ellipsis: true },
            {
              title: '貨品名稱',
              ellipsis: true,
              render: (_, d) =>
                (d.payload.items ?? [])
                  .map((i) => i.name)
                  .filter(Boolean)
                  .join('、') || <span className="muted">未填</span>,
            },
            { title: '數量', className: 'num', width: 130, render: (_, d) => totalsByUnit(d.payload.items ?? []) },
            { title: '更新時間', dataIndex: 'updatedAt', className: 'num nowrap', width: 150, render: dateTimeMinute },
            {
              title: '操作',
              key: 'op',
              width: 220,
              render: (_, d) => (
                <Space>
                  <Button size="small" onClick={() => navigate(`/permits/new?draft=${d.id}`)}>
                    編輯
                  </Button>
                  <Button size="small" type="primary" loading={busyId === d.id} onClick={() => send(d)}>
                    送出
                  </Button>
                  <Popconfirm
                    title="刪除這份草稿？"
                    okText="刪除"
                    cancelText="取消"
                    okButtonProps={{ danger: true }}
                    onConfirm={() => remove(d)}
                  >
                    <Button size="small" type="text" danger>
                      刪除
                    </Button>
                  </Popconfirm>
                </Space>
              ),
            },
          ]}
        />
      </Panel>
    </>
  )
}
