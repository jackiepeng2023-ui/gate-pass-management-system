import { useState } from 'react'
import type { DailyRow } from '../types'

interface Props {
  title: string
  subtitle: string
  rows: DailyRow[]
  field: 'expected' | 'exited' | 'applied'
  unitLabel: string
  today: string
}

function niceMax(max: number): number {
  if (max <= 4) {
    return 4
  }
  const pow = Math.pow(10, Math.floor(Math.log10(max)))
  for (const m of [1, 2, 4, 5, 8, 10]) {
    if (m * pow >= max) {
      return m * pow
    }
  }
  return 10 * pow
}

/**
 * 每日數量長條圖（單一數列）。
 * 形式：比較各日的數量 → 長條；單一數列用單一顏色，不需要圖例。
 * 標示：只在最大值與今天標數字，其餘由座標軸、提示框與下方的每日統計表提供。
 */
export default function DailyChart({ title, subtitle, rows, field, unitLabel, today }: Props) {
  const [tip, setTip] = useState<{ x: number; y: number; row: DailyRow } | null>(null)

  const W = 720
  const H = 220
  const pad = { top: 18, right: 8, bottom: 26, left: 30 }
  const plotW = W - pad.left - pad.right
  const plotH = H - pad.top - pad.bottom
  const values = rows.map((r) => r[field])
  const dataMax = Math.max(0, ...values)
  const max = niceMax(dataMax)
  const band = rows.length > 0 ? plotW / rows.length : plotW
  const barW = Math.max(2, Math.min(24, band - 2))
  const ticks = [0, max / 4, max / 2, (max * 3) / 4, max].filter((t) => Number.isInteger(t))
  const y = (v: number) => pad.top + plotH - (v / max) * plotH
  const labelEvery = Math.max(1, Math.ceil(rows.length / 10))
  const maxIndex = dataMax > 0 ? values.indexOf(dataMax) : -1
  const todayIndex = rows.findIndex((r) => r.date === today)
  // 「今天」一定標示；太靠近它的日期標籤就不畫，避免文字疊在一起
  const showTick = (i: number) =>
    i === todayIndex || (i % labelEvery === 0 && (todayIndex < 0 || Math.abs(i - todayIndex) >= Math.max(2, labelEvery)))

  return (
    <div className="viz">
      <p className="viz-title">{title}</p>
      <p className="viz-sub">{subtitle}</p>
      <div className="viz-plot">
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${title}，${subtitle}`}>
        {ticks.map((t) => (
          <g key={t}>
            <line
              x1={pad.left}
              x2={W - pad.right}
              y1={y(t)}
              y2={y(t)}
              stroke={t === 0 ? 'var(--viz-axis)' : 'var(--viz-grid)'}
              strokeWidth={1}
            />
            <text className="tick" x={pad.left - 6} y={y(t) + 4} textAnchor="end">
              {t}
            </text>
          </g>
        ))}
        {rows.map((r, i) => {
          const v = r[field]
          const cx = pad.left + band * i + band / 2
          const top = y(v)
          const h = pad.top + plotH - top
          const isToday = r.date === today
          const showLabel = v > 0 && (i === maxIndex || isToday)
          const radius = Math.min(4, barW / 2, h)
          return (
            <g key={r.date}>
              {/* 感應區比長條大：整個日期欄位都可以指到 */}
              <rect
                className="hit"
                x={pad.left + band * i}
                y={pad.top}
                width={band}
                height={plotH}
                tabIndex={0}
                aria-label={`${r.date}：${v} ${unitLabel}`}
                onPointerEnter={() => setTip({ x: cx, y: top, row: r })}
                onPointerLeave={() => setTip(null)}
                onFocus={() => setTip({ x: cx, y: top, row: r })}
                onBlur={() => setTip(null)}
              />
              {h > 0 && (
                <path
                  className="bar"
                  d={`M${cx - barW / 2},${pad.top + plotH} V${top + radius} Q${cx - barW / 2},${top} ${cx - barW / 2 + radius},${top} H${cx + barW / 2 - radius} Q${cx + barW / 2},${top} ${cx + barW / 2},${top + radius} V${pad.top + plotH} Z`}
                  pointerEvents="none"
                />
              )}
              {showLabel && (
                <text className="val" x={cx} y={top - 5} textAnchor="middle">
                  {v}
                </text>
              )}
              {showTick(i) && (
                <text className={isToday ? 'tick today' : 'tick'} x={cx} y={H - 8} textAnchor="middle">
                  {isToday ? '今天' : r.date.slice(5).replace('-', '/')}
                </text>
              )}
            </g>
          )
        })}
      </svg>
      {tip && (
        <div className="viz-tip" style={{ left: `${(tip.x / W) * 100}%`, top: `calc(${(tip.y / H) * 100}% - 8px)` }}>
          <b>{tip.row[field]}</b> {unitLabel}
          <div className="d">{tip.row.date}</div>
        </div>
      )}
      </div>
    </div>
  )
}
