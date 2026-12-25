/** Built-in accounts of a standalone deployment. */

export interface AccountView {
  username: string
  displayName: string
  email: string | null
  roles: string[]
  clearance: number
  enabled: boolean
  /** The user has yet to replace the password they were given. */
  temporaryPassword: boolean
  lastLoginAt: string | null
  /** Set only while the account is locked. */
  lockedUntil: string | null
  self: boolean
}

export interface AccountDraft {
  displayName: string
  email: string
  roles: string[]
  clearance: number
}

/** A new temporary password; the server shows it this once. */
export interface IssuedPassword {
  account: AccountView
  password: string
}

export interface AccountCapabilities {
  canManage: boolean
  roles: string[]
}

const ROLES: Record<string, [string, string]> = {
  viewer: ['查看者', '问数和查看共享内容'],
  analyst: ['分析师', '新建看板、分析和告警'],
  sql_explorer: ['SQL 查看', '查看回答使用的 SQL'],
  data_steward: ['数据管理员', '管理数据源、数据集和指标口径'],
  admin: ['平台管理员', '管理权限、模型和账号，不受行权限限制'],
  supply_analyst: ['供应链分析师', '查看供应链数据'],
}

export function roleLabel(role: string): string {
  return ROLES[role]?.[0] ?? role
}

/** The roles that say most about what someone may do, widest first. */
const RANK = ['admin', 'data_steward', 'analyst', 'supply_analyst', 'sql_explorer', 'viewer']

/** Someone's roles in a few words: the widest one, and how many there are. */
export function roleSummary(roles: string[]): string {
  const main = RANK.find((role) => roles.includes(role)) ?? roles[0]
  if (!main) return ''
  return roles.length > 1 ? `${roleLabel(main)}等 ${roles.length} 个角色` : roleLabel(main)
}

export function roleHint(role: string): string {
  return ROLES[role]?.[1] ?? '查看限定该角色的业务域'
}

/** Roles to offer: those the server allows, and any the account already has. */
export function roleChoices(allowed: string[], current: string[]): string[] {
  return [...new Set([...allowed, ...current])]
}

export const MIN_PASSWORD = 8
/** The server hashes with BCrypt, which reads no further than this many bytes. */
export const MAX_PASSWORD_BYTES = 72

const USERNAME = /^[a-z0-9][a-z0-9._@-]{1,63}$/
const EMAIL = /^[^\s@<>",;]+@[^\s@<>",;]+\.[^\s@<>",;]+$/

export type DraftErrors = Partial<Record<'username' | keyof AccountDraft, string>>

/** What is wrong with a form; empty when it can be sent. The username only counts when given. */
export function checkAccount(draft: AccountDraft, username?: string): DraftErrors {
  const out: DraftErrors = {}
  if (username !== undefined && !USERNAME.test(username.trim().toLowerCase())) {
    out.username = '2 到 64 位字母、数字或 . _ - @，以字母或数字开头'
  }
  if (!draft.displayName.trim()) out.displayName = '请填写姓名'
  if (draft.email.trim() && !EMAIL.test(draft.email.trim())) out.email = '邮箱格式不正确'
  if (!draft.roles.length) out.roles = '请至少选择一个角色'
  return out
}

/** Why a new password cannot be used, or null. */
export function checkPassword(current: string, next: string, again: string): string | null {
  if (!current) return '请输入当前密码'
  if ([...next].length < MIN_PASSWORD) return `新密码至少 ${MIN_PASSWORD} 位`
  if (new TextEncoder().encode(next).length > MAX_PASSWORD_BYTES) {
    return '新密码过长，最多 72 个字母或数字，或 24 个汉字'
  }
  if (next === current) return '新密码不能与当前密码相同'
  if (next !== again) return '两次输入的新密码不一致'
  return null
}

export type AccountState = 'disabled' | 'locked' | 'temporary' | 'active'

export function accountState(a: AccountView): AccountState {
  if (!a.enabled) return 'disabled'
  if (a.lockedUntil) return 'locked'
  return a.temporaryPassword ? 'temporary' : 'active'
}

type Call = <T>(path: string, init?: RequestInit) => Promise<T>

const BASE = '/api/v1/accounts'
const one = (username: string) => `${BASE}/${encodeURIComponent(username)}`

export const accountsApi = (call: Call) => ({
  capabilities: () => call<AccountCapabilities>(`${BASE}/capabilities`),
  list: () => call<AccountView[]>(BASE),
  create: (username: string, draft: AccountDraft) =>
    call<IssuedPassword>(BASE, { method: 'POST', body: JSON.stringify({ username, ...draft }) }),
  update: (username: string, draft: AccountDraft) =>
    call<AccountView>(one(username), { method: 'PUT', body: JSON.stringify(draft) }),
  enable: (username: string, enabled: boolean) =>
    call<AccountView>(`${one(username)}/state`, {
      method: 'PUT',
      body: JSON.stringify({ enabled }),
    }),
  resetPassword: (username: string) =>
    call<IssuedPassword>(`${one(username)}/password`, { method: 'POST' }),
  unlock: (username: string) => call<AccountView>(`${one(username)}/lock`, { method: 'DELETE' }),
})
