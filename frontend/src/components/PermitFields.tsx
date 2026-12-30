import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { AutoComplete, Button, Col, Form, Input, InputNumber, Row, Select } from 'antd'
import { useMeta } from '../auth'
import type { Approver } from '../types'

export interface ItemValue {
  name?: string
  spec?: string
  quantity?: number | null
  unit?: string
  remark?: string
}

export const EMPTY_ITEM: ItemValue = { name: '', spec: '', quantity: null, unit: undefined, remark: '' }

/** 攜出對象、事由、備註（線上申請與紙本補登共用）。 */
export function RecipientFields() {
  const meta = useMeta()
  return (
    <>
      <Row gutter={16}>
        <Col xs={24} md={6}>
          <Form.Item name="recipientType" label="攜出對象類別" rules={[{ required: true, message: '請選擇攜出對象類別' }]}>
            <Select options={meta.recipientTypes.map((t) => ({ value: t.code, label: t.label }))} placeholder="請選擇" />
          </Form.Item>
        </Col>
        <Col xs={24} md={10}>
          <Form.Item
            name="recipientName"
            label="攜出對象名稱"
            rules={[
              { required: true, whitespace: true, message: '請填寫攜出對象名稱' },
              { max: 100, message: '最多 100 個字' },
            ]}
          >
            <Input placeholder="公司或人員名稱，例如：大同物流有限公司" maxLength={100} />
          </Form.Item>
        </Col>
        <Col xs={24} md={8}>
          <Form.Item
            name="recipientPhone"
            label="聯絡電話"
            rules={[
              { pattern: /^[0-9+()#\- ]*$/, message: '只能包含數字與 + - ( ) # 空白' },
              { max: 30, message: '最多 30 個字元' },
            ]}
          >
            <Input placeholder="選填" maxLength={30} inputMode="tel" />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={16}>
        <Col xs={24} md={6}>
          <Form.Item name="purpose" label="事由" rules={[{ max: 100, message: '最多 100 個字' }]}>
            <AutoComplete
              options={meta.purposes.map((p) => ({ value: p }))}
              placeholder="選填，可自行輸入"
              maxLength={100}
              allowClear
            />
          </Form.Item>
        </Col>
        <Col xs={24} md={18}>
          <Form.Item name="remark" label="備註" rules={[{ max: 500, message: '最多 500 個字' }]}>
            <Input placeholder="選填" maxLength={500} />
          </Form.Item>
        </Col>
      </Row>
    </>
  )
}

/** 貨品明細：至少一筆，最多 50 筆。 */
export function ItemsEditor() {
  const meta = useMeta()
  return (
    <Form.List name="items">
      {(fields, { add, remove }) => (
        <>
          <div className="items-scroll">
            <table className="items-editor">
              <thead>
                <tr>
                  <th>項次</th>
                  <th style={{ width: '26%' }}>貨品名稱</th>
                  <th style={{ width: '24%' }}>規格／型號（選填）</th>
                  <th style={{ width: 120 }}>數量</th>
                  <th style={{ width: 110 }}>單位</th>
                  <th>備註（選填）</th>
                  <th aria-label="操作" />
                </tr>
              </thead>
              <tbody>
                {fields.map((field, index) => (
                  <tr key={field.key}>
                    <td className="no">{index + 1}</td>
                    <td>
                      <Form.Item
                        name={[field.name, 'name']}
                        rules={[
                          { required: true, whitespace: true, message: '請填寫貨品名稱' },
                          { max: 100, message: '最多 100 個字' },
                        ]}
                      >
                        <Input placeholder="例如：電腦設備" maxLength={100} aria-label={`第 ${index + 1} 項貨品名稱`} />
                      </Form.Item>
                    </td>
                    <td>
                      <Form.Item name={[field.name, 'spec']} rules={[{ max: 200, message: '最多 200 個字' }]}>
                        <Input maxLength={200} aria-label={`第 ${index + 1} 項規格`} placeholder="規格／型號" />
                      </Form.Item>
                    </td>
                    <td>
                      <Form.Item
                        name={[field.name, 'quantity']}
                        rules={[
                          { required: true, message: '請填寫數量' },
                          { type: 'number', min: 0.001, message: '數量必須大於 0' },
                        ]}
                      >
                        <InputNumber
                          min={0}
                          max={999999999}
                          precision={3}
                          formatter={(v) => (v === undefined || v === null || String(v) === '' ? '' : String(Number(v)))}
                          style={{ width: '100%' }}
                          placeholder="數量"
                          aria-label={`第 ${index + 1} 項數量`}
                        />
                      </Form.Item>
                    </td>
                    <td>
                      <Form.Item name={[field.name, 'unit']} rules={[{ required: true, message: '請選擇單位' }]}>
                        <Select
                          showSearch
                          options={meta.units.map((u) => ({ value: u, label: u }))}
                          placeholder="單位"
                          aria-label={`第 ${index + 1} 項單位`}
                        />
                      </Form.Item>
                    </td>
                    <td>
                      <Form.Item name={[field.name, 'remark']} rules={[{ max: 200, message: '最多 200 個字' }]}>
                        <Input maxLength={200} aria-label={`第 ${index + 1} 項備註`} placeholder="備註" />
                      </Form.Item>
                    </td>
                    <td className="del">
                      <Button
                        type="text"
                        icon={<DeleteOutlined />}
                        aria-label={`刪除第 ${index + 1} 項`}
                        disabled={fields.length === 1}
                        onClick={() => remove(field.name)}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Button
            type="dashed"
            icon={<PlusOutlined />}
            onClick={() => add({ ...EMPTY_ITEM })}
            disabled={fields.length >= 50}
            block
          >
            新增貨品
          </Button>
        </>
      )}
    </Form.List>
  )
}

/** 指定核准主管（FR-03）：只列出申請單位內的一級、二級主管。 */
export function ApproverSelect({
  approvers,
  loading,
  label = '核准主管',
}: {
  approvers: Approver[]
  loading?: boolean
  label?: string
}) {
  return (
    <Form.Item
      name="approverEmpNo"
      label={label}
      rules={[{ required: true, message: `請指定${label}` }]}
      extra={
        approvers.length === 0 && !loading
          ? '申請單位目前沒有可指定的一級或二級主管，請洽總務單位確認 ERP 的主管資料。'
          : '只能指定申請單位內的一級或二級主管；二級主管請假時，可改指定一級主管。'
      }
    >
      <Select
        loading={loading}
        placeholder="請選擇"
        notFoundContent="沒有可指定的主管"
        options={approvers.map((a) => ({
          value: a.empNo,
          label: `${a.name}（${a.managerLevelLabel}${a.title ? `・${a.title}` : ''}）`,
        }))}
      />
    </Form.Item>
  )
}
