// 與後端 API 對應的資料型別

export type Status = 'PENDING' | 'APPROVED' | 'RETURNED' | 'EXITED' | 'CANCELLED' | 'EXPIRED'

export type Role = 'EMPLOYEE' | 'MANAGER' | 'GUARD' | 'GA' | 'ADMIN'

export interface Me {
  empNo: string
  name: string
  email: string | null
  deptCode: string | null
  deptName: string | null
  title: string | null
  managerLevel: number
  managerLevelLabel: string
  roles: Role[]
  canPaperBackfill: boolean
  passwordChangeEnabled: boolean
}

export interface Option {
  code: string
  label: string
}

export interface Meta {
  systemName: string
  companyName: string
  timezone: string
  accountSource: string
  directoryManaged: boolean
  mailEnabled: boolean
  statuses: Option[]
  recipientTypes: Option[]
  units: string[]
  purposes: string[]
  validityDays: number
  maxExpectedDays: number
  paperDeadlineDays: number
  allowResubmitExpired: boolean
}

export interface PublicMeta {
  systemName: string
  companyName: string
  lockMaxFailures: number
  lockHours: number
}

export interface Item {
  lineNo: number
  name: string
  spec: string | null
  quantity: number
  unit: string
  remark: string | null
}

export interface Permit {
  id: number
  permitNo: string
  source: 'ONLINE' | 'PAPER'
  status: Status
  applicantEmpNo: string
  applicantName: string
  deptCode: string
  deptName: string
  applyDate: string
  expectedExitDate: string
  recipientType: string
  recipientName: string
  recipientPhone: string | null
  purpose: string | null
  remark: string | null
  approverEmpNo: string
  approverName: string
  approverLevel: number
  revision: number
  submittedAt: string
  approvedAt: string | null
  expiresAt: string | null
  exitedAt: string | null
  exitedByEmpNo: string | null
  exitedByName: string | null
  returnedAt: string | null
  returnedByRole: 'MANAGER' | 'GUARD' | null
  returnReason: string | null
  cancelledAt: string | null
  cancelReason: string | null
  paperSerial: string | null
  paperExitDate: string | null
  lateReason: string | null
  version: number
  items: Item[]
}

export interface Summary {
  id: number
  permitNo: string
  source: 'ONLINE' | 'PAPER'
  status: Status
  statusLabel: string
  applicantEmpNo: string
  applicantName: string
  deptName: string
  applyDate: string
  expectedExitDate: string
  recipientType: string
  recipientTypeLabel: string
  recipientName: string
  approverEmpNo: string
  approverName: string
  submittedAt: string
  approvedAt: string | null
  expiresAt: string | null
  exitedAt: string | null
  exitedByName: string | null
  returnedByRole: string | null
  returnReason: string | null
  paperSerial: string | null
  paperExitDate: string | null
  itemNames: string | null
  quantitySummary: string | null
  itemCount: number
  version: number
}

export interface AuditEvent {
  id: number
  permitId: number | null
  permitNo: string | null
  action: string
  actionLabel: string
  actorEmpNo: string
  actorName: string
  actorRole: string
  occurredAt: string
  detail: Record<string, unknown>
  clientIp: string | null
  hash: string
}

export interface AttachmentInfo {
  id: number
  filename: string
  contentType: string
  sizeBytes: number
  sha256: string
  uploadedBy: string
  uploadedAt: string
}

export interface Detail {
  permit: Permit
  statusLabel: string
  recipientTypeLabel: string
  actions: string[]
  events: AuditEvent[]
  attachments: AttachmentInfo[]
}

export interface Page<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export interface Approver {
  empNo: string
  name: string
  title: string | null
  managerLevel: number
  managerLevelLabel: string
}

export interface Department {
  code: string
  name: string
  active: boolean
}

export interface Dashboard {
  counts: Record<Status, number>
  drafts: number
  recent: Summary[]
  approvalsPending: number
  gateAwaiting: number
  recentExpired: number
}

export interface DraftPayload {
  expectedExitDate?: string | null
  recipientType?: string | null
  recipientName?: string | null
  recipientPhone?: string | null
  purpose?: string | null
  remark?: string | null
  approverEmpNo?: string | null
  items?: Partial<Item>[] | null
}

export interface Draft {
  id: number
  title: string
  template: boolean
  payload: DraftPayload
  createdAt: string
  updatedAt: string
}

export interface GateLookup {
  found: boolean
  viewable: boolean
  canExit: boolean
  status: Status | null
  statusLabel: string | null
  tone: 'success' | 'warning' | 'error'
  message: string
  permit: Permit | null
}

export interface Inspection {
  id: number
  permitId: number
  permitNo: string
  guardEmpNo: string
  guardName: string
  method: 'SCAN' | 'MANUAL'
  result: 'EXITED' | 'RETURNED'
  reason: string | null
  itemSummary: string | null
  inspectedAt: string
  applicantName: string
  recipientName: string
}

export interface GateOverview {
  awaitingCount: number
  awaiting: Summary[]
  recent: Inspection[]
}

export interface StatsCards {
  appliedToday: number
  pendingApproval: number
  awaitingExit: number
  exitedToday: number
  expiredInRange: number
  expectedToday: number
  expectedTomorrow: number
}

export interface DailyRow {
  date: string
  applied: number
  approved: number
  exited: number
  expired: number
  expected: number
}

export interface DeptRow {
  deptName: string
  total: number
  pending: number
  approved: number
  exited: number
  returned: number
  cancelled: number
  expired: number
}

export interface Stats {
  from: string
  to: string
  cards: StatsCards
  daily: DailyRow[]
  departments: DeptRow[]
}

export interface ExpiredRow {
  id: number
  permitNo: string
  deptCode: string
  deptName: string
  applicantName: string
  recipientName: string
  approverName: string
  approvedAt: string
  expiresAt: string
  items: string
}

export interface DigestResult {
  period: string
  from: string
  to: string
  permits: number
  departments: number
  managerMails: number
  gaMails: number
  departmentsWithoutManager: string[]
  alreadyDone: boolean
}

export interface NotificationView {
  id: number
  type: string
  typeLabel: string
  recipientEmpNo: string | null
  recipientName: string | null
  recipientEmail: string | null
  subject: string
  body: string
  status: 'PENDING' | 'SENT' | 'FAILED' | 'SKIPPED'
  attempts: number
  error: string | null
  ref: string | null
  createdAt: string
  sentAt: string | null
}

export interface UserView {
  empNo: string
  name: string
  email: string | null
  deptCode: string | null
  deptName: string | null
  title: string | null
  managerLevel: number
  managerLevelLabel: string
  active: boolean
  canPaperBackfill: boolean
  roles: ('GUARD' | 'GA' | 'ADMIN')[]
  lastLoginAt: string | null
  lockedUntil: string | null
}

export interface SettingEntry {
  key: string
  label: string
  help: string
  type: 'TEXT' | 'INT' | 'BOOL' | 'LIST'
  value: string
  defaultValue: string
}

export interface SystemInfo {
  accountSource: string
  directoryManaged: boolean
  mailEnabled: boolean
  mailFrom: string
  timezone: string
  lockMaxFailures: number
  lockHours: number
  weeklyDigestCron: string
}

export interface VerifyResult {
  ok: boolean
  count: number
  brokenAtId: number | null
  message: string
  verifiedAt: string
}
