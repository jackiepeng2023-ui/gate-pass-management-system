import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react'
import type { ReactNode } from 'react'
import { api, AUTH_EXPIRED_EVENT } from './api'
import { setTimezone } from './format'
import type { Dashboard, Me, Meta, Role } from './types'

interface Badges {
  approvals: number
  gate: number
}

interface AuthState {
  user: Me | null
  meta: Meta | null
  loading: boolean
  /** 工作階段逾時被登出時為 true，登入頁據此顯示提示。 */
  expired: boolean
  badges: Badges
  login: (employeeNo: string, password: string) => Promise<Me>
  logout: () => Promise<void>
  refreshBadges: () => void
  has: (...roles: Role[]) => boolean
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<Me | null>(null)
  const [meta, setMeta] = useState<Meta | null>(null)
  const [loading, setLoading] = useState(true)
  const [expired, setExpired] = useState(false)
  const [badges, setBadges] = useState<Badges>({ approvals: 0, gate: 0 })

  const loadMeta = useCallback(async () => {
    const m = await api.get<Meta>('/api/meta')
    setTimezone(m.timezone)
    setMeta(m)
  }, [])

  const refreshBadges = useCallback(() => {
    api
      .get<Dashboard>('/api/dashboard')
      .then((d) => setBadges({ approvals: d.approvalsPending, gate: d.gateAwaiting }))
      .catch(() => undefined)
  }, [])

  useEffect(() => {
    let cancelled = false
    api
      .get<{ authenticated: boolean; user: Me | null }>('/api/auth/session', undefined, { silentAuth: true })
      .then(async (s) => {
        if (cancelled) {
          return
        }
        if (s.authenticated && s.user) {
          await loadMeta()
          setUser(s.user)
        }
      })
      .catch(() => undefined)
      .finally(() => {
        if (!cancelled) {
          setLoading(false)
        }
      })
    return () => {
      cancelled = true
    }
  }, [loadMeta])

  useEffect(() => {
    const onExpired = () => {
      setUser((current) => {
        if (current) {
          setExpired(true)
        }
        return null
      })
    }
    window.addEventListener(AUTH_EXPIRED_EVENT, onExpired)
    return () => window.removeEventListener(AUTH_EXPIRED_EVENT, onExpired)
  }, [])

  useEffect(() => {
    if (!user) {
      return
    }
    refreshBadges()
    const timer = window.setInterval(refreshBadges, 60_000)
    return () => window.clearInterval(timer)
  }, [user, refreshBadges])

  const login = useCallback(
    async (employeeNo: string, password: string) => {
      const s = await api.post<{ user: Me }>('/api/auth/login', { employeeNo, password }, { silentAuth: true })
      await loadMeta()
      setExpired(false)
      setUser(s.user)
      return s.user
    },
    [loadMeta],
  )

  const logout = useCallback(async () => {
    try {
      await api.post('/api/auth/logout', {}, { silentAuth: true })
    } finally {
      setUser(null)
      setExpired(false)
    }
  }, [])

  const value = useMemo<AuthState>(
    () => ({
      user,
      meta,
      loading,
      expired,
      badges,
      login,
      logout,
      refreshBadges,
      has: (...roles: Role[]) => !!user && roles.some((r) => user.roles.includes(r)),
    }),
    [user, meta, loading, expired, badges, login, logout, refreshBadges],
  )

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

// eslint-disable-next-line react/only-export-components
export function useAuth(): AuthState {
  const ctx = useContext(AuthContext)
  if (!ctx) {
    throw new Error('useAuth 必須在 AuthProvider 內使用')
  }
  return ctx
}

/** 目前登入者一定存在的畫面使用（已由路由守衛保證）。 */
// eslint-disable-next-line react/only-export-components
export function useMe(): Me {
  const { user } = useAuth()
  if (!user) {
    throw new Error('尚未登入')
  }
  return user
}

// eslint-disable-next-line react/only-export-components
export function useMeta(): Meta {
  const { meta } = useAuth()
  if (!meta) {
    throw new Error('系統資料尚未載入')
  }
  return meta
}
