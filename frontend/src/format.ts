// 日期、時間、數量的顯示格式。時間一律以系統設定的業務時區（預設 Asia/Taipei）顯示。

let zone = 'Asia/Taipei'

export function setTimezone(tz: string) {
  zone = tz
}

function parts(iso: string, withSeconds: boolean): Record<string, string> {
  const fmt = new Intl.DateTimeFormat('en-CA', {
    timeZone: zone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: withSeconds ? '2-digit' : undefined,
    hourCycle: 'h23',
  })
  const out: Record<string, string> = {}
  for (const p of fmt.formatToParts(new Date(iso))) {
    out[p.type] = p.value
  }
  return out
}

/** 精確到秒：2026-12-29 14:32:10 */
export function dateTime(iso: string | null | undefined): string {
  if (!iso) {
    return ''
  }
  const p = parts(iso, true)
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}:${p.second}`
}

/** 到分鐘：2026-12-29 14:32 */
export function dateTimeMinute(iso: string | null | undefined): string {
  if (!iso) {
    return ''
  }
  const p = parts(iso, false)
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}`
}

/** 有效期限：後端存的是「失效的那一刻」（隔日 00:00:00），顯示為最後有效的時間 23:59:59。 */
export function validUntil(expiresAtIso: string | null | undefined): string {
  if (!expiresAtIso) {
    return ''
  }
  return dateTime(new Date(new Date(expiresAtIso).getTime() - 1000).toISOString())
}

/** 業務時區的今天：YYYY-MM-DD */
export function today(): string {
  const p = parts(new Date().toISOString(), false)
  return `${p.year}-${p.month}-${p.day}`
}

export function addDays(date: string, days: number): string {
  const d = new Date(`${date}T00:00:00Z`)
  d.setUTCDate(d.getUTCDate() + days)
  return d.toISOString().slice(0, 10)
}

export function quantity(n: number): string {
  return Number(n).toLocaleString('zh-TW', { maximumFractionDigits: 3 })
}

export function fileSize(bytes: number): string {
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(0)} KB`
  }
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

/** 不同單位分開合計，例如「20 件、5 箱」。 */
export function totalsByUnit(items: { quantity?: number | null; unit?: string | null }[]): string {
  const totals = new Map<string, number>()
  for (const it of items) {
    if (it.unit && it.quantity) {
      totals.set(it.unit, (totals.get(it.unit) ?? 0) + Number(it.quantity))
    }
  }
  return Array.from(totals.entries())
    .map(([unit, q]) => `${quantity(q)} ${unit}`)
    .join('、')
}
