// 後端 API 呼叫：統一處理 Cookie、CSRF 權杖與錯誤格式。

export class ApiError extends Error {
  status: number
  code: string
  fields: Record<string, string>
  traceId: string | null

  constructor(status: number, code: string, message: string, fields: Record<string, string>, traceId: string | null) {
    super(message)
    this.status = status
    this.code = code
    this.fields = fields
    this.traceId = traceId
  }
}

/** 登入逾時時通知整個應用程式（由 AuthProvider 監聽並導回登入頁）。 */
export const AUTH_EXPIRED_EVENT = 'gatepass:auth-expired'

function csrfToken(): string {
  const m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/)
  return m ? decodeURIComponent(m[1]) : ''
}

async function parseError(res: Response): Promise<ApiError> {
  try {
    const data = await res.json()
    return new ApiError(res.status, data.code ?? 'ERROR', data.message ?? '操作失敗', data.fields ?? {}, data.traceId ?? null)
  } catch {
    return new ApiError(res.status, 'ERROR', res.status >= 500 ? '系統暫時無法回應，請稍後再試' : '操作失敗', {}, null)
  }
}

interface RequestOptions {
  /** true 時，401 不觸發全域的「登入逾時」處理（登入頁自己處理）。 */
  silentAuth?: boolean
}

async function request<T>(method: string, path: string, body?: unknown, options: RequestOptions = {}, retried = false): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  const init: RequestInit = { method, credentials: 'same-origin', headers }
  if (method !== 'GET') {
    headers['X-XSRF-TOKEN'] = csrfToken()
  }
  if (body instanceof FormData) {
    init.body = body
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(body)
  }

  let res: Response
  try {
    res = await fetch(path, init)
  } catch {
    throw new ApiError(0, 'NETWORK', '無法連線到伺服器，請確認網路後再試', {}, null)
  }

  if (res.ok) {
    if (res.status === 204) {
      return undefined as T
    }
    return (await res.json()) as T
  }

  const err = await parseError(res)
  // 安全權杖過期（例如頁面開著放太久）：重新取得後自動重送一次
  if (err.code === 'CSRF' && !retried) {
    await fetch('/api/auth/session', { credentials: 'same-origin' })
    return request<T>(method, path, body, options, true)
  }
  if (res.status === 401 && err.code === 'UNAUTHENTICATED' && !options.silentAuth) {
    window.dispatchEvent(new Event(AUTH_EXPIRED_EVENT))
  }
  throw err
}

function query(params?: Record<string, unknown>): string {
  if (!params) {
    return ''
  }
  const sp = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      sp.set(k, String(v))
    }
  }
  const s = sp.toString()
  return s ? `?${s}` : ''
}

export const api = {
  get: <T>(path: string, params?: Record<string, unknown>, options?: RequestOptions) =>
    request<T>('GET', path + query(params), undefined, options),
  post: <T>(path: string, body?: unknown, options?: RequestOptions) => request<T>('POST', path, body ?? {}, options),
  put: <T>(path: string, body?: unknown) => request<T>('PUT', path, body ?? {}),
  delete: <T>(path: string) => request<T>('DELETE', path),
  /** 匯出等需要帶查詢條件的下載網址。 */
  url: (path: string, params?: Record<string, unknown>) => path + query(params),
}

export function errorMessage(e: unknown): string {
  if (e instanceof ApiError) {
    return e.traceId ? `${e.message}（追蹤碼 ${e.traceId.slice(0, 8)}）` : e.message
  }
  return '發生未預期的錯誤'
}
