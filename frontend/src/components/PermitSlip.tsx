import { dateTime, quantity, totalsByUnit, validUntil } from '../format'
import type { Permit } from '../types'

const STAMP: Record<Permit['status'], string> = {
  PENDING: '待簽核',
  APPROVED: '已核准',
  RETURNED: '退回',
  EXITED: '已出廠',
  CANCELLED: '已作廢',
  EXPIRED: '已失效',
}

const LEVEL = ['', '一級主管', '二級主管']

/**
 * 放行單的單據呈現：與列印的 PDF 同一套資訊結構（單號、條碼、基本資料、貨品明細、簽核欄）。
 * 經辦、主管、警衛、總務看到的是同一張單。
 */
export default function PermitSlip({
  permit,
  companyName,
  recipientTypeLabel,
}: {
  permit: Permit
  companyName: string
  recipientTypeLabel: string
}) {
  const paper = permit.source === 'PAPER'
  const approved = !!permit.approvedAt
  return (
    <article className="slip" aria-label={`放行單 ${permit.permitNo}`}>
      <header className="slip-head">
        <div>
          <div className="co">{companyName}</div>
          <h2>{paper ? '出廠放行單（紙本補登）' : '出廠放行單'}</h2>
          <span className="stamp" data-s={permit.status}>
            {paper && permit.status === 'EXITED'
              ? '已留存'
              : permit.status === 'CANCELLED' && !approved
                ? '已撤回'
                : STAMP[permit.status]}
          </span>
        </div>
        {!paper && (
          <div className="slip-barcode">
            <img src={`/api/permits/${permit.id}/barcode.svg`} alt={`單號 ${permit.permitNo} 的一維條碼`} />
          </div>
        )}
      </header>

      <div className="slip-grid">
        <div className="k">放行單號</div>
        <div className="v permit-no">{permit.permitNo}</div>
        <div className="k">申請日期</div>
        <div className="v num">{permit.applyDate}</div>

        <div className="k">{paper ? '補登人' : '申請人'}</div>
        <div className="v">
          {permit.applicantName}（{permit.applicantEmpNo}）
        </div>
        <div className="k">申請單位</div>
        <div className="v">{permit.deptName}</div>

        <div className="k">攜出對象</div>
        <div className="v">
          {recipientTypeLabel}　{permit.recipientName}
        </div>
        <div className="k">聯絡電話</div>
        <div className="v num">{permit.recipientPhone || '—'}</div>

        {paper ? (
          <>
            <div className="k">紙本單號</div>
            <div className="v permit-no">{permit.paperSerial}</div>
            <div className="k">出廠日期</div>
            <div className="v num">{permit.paperExitDate}</div>
          </>
        ) : (
          <>
            <div className="k">預計出廠日期</div>
            <div className="v num">{permit.expectedExitDate}</div>
            <div className="k">有效期限</div>
            <div className="v num">{permit.expiresAt ? `${validUntil(permit.expiresAt)} 前出廠` : '核准後起算'}</div>
          </>
        )}

        <div className="k">事由</div>
        <div className="v wide">{permit.purpose || '—'}</div>

        <div className="k">備註</div>
        <div className="v wide">{permit.remark || '—'}</div>

        {permit.lateReason && (
          <>
            <div className="k">逾期補登原因</div>
            <div className="v wide">{permit.lateReason}</div>
          </>
        )}
      </div>

      <table className="items">
        <thead>
          <tr>
            <th style={{ width: 56 }}>項次</th>
            <th>貨品名稱</th>
            <th>規格／型號</th>
            <th className="q">數量</th>
            <th>單位</th>
            <th>備註</th>
          </tr>
        </thead>
        <tbody>
          {permit.items.map((it) => (
            <tr key={it.lineNo}>
              <td className="num">{it.lineNo}</td>
              <td>{it.name}</td>
              <td>{it.spec || ''}</td>
              <td className="q">{quantity(it.quantity)}</td>
              <td>{it.unit}</td>
              <td>{it.remark || ''}</td>
            </tr>
          ))}
        </tbody>
        <tfoot>
          <tr>
            <td colSpan={6}>
              合計　{permit.items.length} 項：{totalsByUnit(permit.items)}
            </td>
          </tr>
        </tfoot>
      </table>

      <div className="slip-sign">
        <div>
          <div className="k">{paper ? '審核主管' : '核准主管'}</div>
          <div className="who">
            {permit.approverName}（{LEVEL[permit.approverLevel]}）
          </div>
          <div className="when">{approved ? `核准　${dateTime(permit.approvedAt)}` : '尚未核准'}</div>
        </div>
        <div>
          <div className="k">警衛查驗</div>
          {paper ? (
            <div className="when">紙本流程放行，見掃描附件</div>
          ) : permit.exitedAt ? (
            <>
              <div className="who">{permit.exitedByName}</div>
              <div className="when">出廠　{dateTime(permit.exitedAt)}</div>
            </>
          ) : (
            <div className="when">尚未出廠</div>
          )}
        </div>
        <div>
          <div className="k">送審</div>
          <div className="when">{dateTime(permit.submittedAt)}</div>
          {permit.revision > 1 && <div className="when">第 {permit.revision} 次送審</div>}
        </div>
      </div>
    </article>
  )
}
