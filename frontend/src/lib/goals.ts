import { call } from './api'
import { requestKey } from './reconciliation'

export interface GoalCandidate {
  metricKey: string
  metricName: string
  orgDimension: string
  orgName: string
  orgIds: string[]
}
export interface VisibleGoal extends GoalCandidate {
  planId: string
  month: string
  metricSynonyms: string[]
}
export interface GoalCapabilities {
  enabled: boolean
  progressEnabled: boolean
  canCreate: boolean
}
export interface GoalPlan {
  planId: string
  month: string
  metricKey: string
  orgDimension: string
  lockRev: number
  headEvent: number
  openRev?: number | null
}
export interface GoalGrant {
  principalType: 'USER' | 'GROUP'
  principalId: string
  orgId: string
  permission: 'MANAGE' | 'REVIEW' | 'READ'
  expiresAt?: string | null
}
export interface GoalVersion {
  revision: number
  workflowRev: number
  kind: 'SET' | 'WITHDRAW'
  state: keyof typeof versionNames
  creator: string
  submittedBy?: string | null
  approvedBy?: string | null
  eventNo?: number | null
  effectiveAt?: string | null
  reason: string
  sourceBatch: string
}
export interface GoalHistory {
  plan: GoalPlan
  metricName: string
  orgName: string
  orgIds: string[]
  manage: boolean
  review: boolean
  administer: boolean
  grants: GoalGrant[]
  versions: GoalVersion[]
  actions: { revision: number; seq: number; actor: string; at: string; operation: string }[]
}
export interface GoalAmount {
  orgCode: string
  parentCode: string
  amount: string
}
export interface GoalPreview {
  valid: boolean
  previewId?: string
  expiresAt?: string
  errors: { file: string; row: number; field: string; code: string }[]
  summary: { count: number; examples: GoalAmount[]; unallocated: Record<string, string> }
}

export const versionNames = {
  DRAFT: '草稿',
  SUBMITTED: '待审核',
  APPROVED: '待发布',
  PUBLISHED: '已发布',
  REJECTED: '已退回',
  CANCELLED: '已取消',
}
export const verbs = {
  submit: '提交审核',
  approve: '审核通过',
  reject: '退回',
  cancel: '取消草稿',
  recall: '撤回提交',
  publish: '确认发布',
}
export function actions(h: GoalHistory, v: GoalVersion, user: string): (keyof typeof verbs)[] {
  if (h.plan.openRev !== v.revision) return []
  if (v.state === 'DRAFT' && h.manage) return ['submit', 'cancel']
  if (v.state === 'SUBMITTED') {
    if (v.submittedBy === user && h.manage) return ['recall']
    if (h.review && v.creator !== user && v.submittedBy !== user) return ['approve', 'reject']
  }
  if (v.state === 'APPROVED')
    return h.administer ? ['publish', 'cancel'] : h.manage ? ['cancel'] : []
  return []
}

export function amountDiff(amount: string, base: string) {
  const cents = (value: string) => {
    const [whole = '0', decimal = ''] = value.split('.')
    return BigInt(whole) * 100n + BigInt(decimal.padEnd(2, '0'))
  }
  const diff = cents(amount) - cents(base)
  const abs = diff < 0n ? -diff : diff
  return (
    (diff < 0n ? '−' : diff === 0n ? '' : '+') +
    String(abs / 100n) +
    '.' +
    String(abs % 100n).padStart(2, '0')
  )
}
export function pairAmounts(items: GoalAmount[], base: GoalAmount[]) {
  const left = new Map(items.map((x) => [x.orgCode, x]))
  const right = new Map(base.map((x) => [x.orgCode, x]))
  return Array.from(new Set([...left.keys(), ...right.keys()])).map((org) => {
    const now = left.get(org),
      before = right.get(org)
    return {
      org,
      now,
      before,
      diff:
        !now || !before
          ? null
          : now.parentCode === before.parentCode
            ? amountDiff(now.amount, before.amount)
            : '归属变化',
    }
  })
}
export function goalKey() {
  const raw = requestKey()
  return [
    raw.slice(0, 8),
    raw.slice(8, 12),
    '4' + raw.slice(13, 16),
    '8' + raw.slice(17, 20),
    raw.slice(20),
  ].join('-')
}
const base = '/api/v1/goals'
const path = (id: string) => base + '/plans/' + encodeURIComponent(id)
const write = <T>(url: string, body: unknown, key: string, method = 'POST') =>
  call<T>(url, {
    method,
    headers: { 'Idempotency-Key': key },
    body: body instanceof FormData ? body : JSON.stringify(body),
  })
function upload(lines: File, curve: File | null) {
  const data = new FormData()
  data.set('lines', lines)
  if (curve) data.set('curve', curve)
  return data
}
export const visibleGoals = () => call<VisibleGoal[]>(base + '/visible')
export const goals = {
  published: (planId: string, orgId: string) =>
    call<{ orgId: string; target: string | null }>(base + '/resolve', {
      method: 'POST',
      body: JSON.stringify({ planId, orgId, selector: 'CURRENT' }),
    }),
  capabilities: () => call<GoalCapabilities>(base + '/capabilities'),
  list: () => call<GoalPlan[]>(base + '/plans'),
  candidates: () => call<GoalCandidate[]>(base + '/candidates'),
  history: (id: string) => call<GoalHistory>(path(id) + '/history'),
  amounts: (id: string, rev: number) =>
    call<GoalAmount[]>(path(id) + '/revisions/' + rev + '/amounts'),
  create: (month: string, c: GoalCandidate, key: string) =>
    write<GoalPlan>(
      base + '/plans',
      { month, metricKey: c.metricKey, orgDimension: c.orgDimension },
      key,
    ),
  grant: (p: GoalPlan, grants: GoalGrant[], key: string) =>
    write<GoalPlan>(path(p.planId) + '/grants', { expectedRev: p.lockRev, grants }, key, 'PUT'),
  preview: (id: string, lines: File, curve: File | null) =>
    call<GoalPreview>(path(id) + '/imports/preview', {
      method: 'POST',
      body: upload(lines, curve),
    }),
  commit: (
    p: GoalPlan,
    files: { lines: File; curve: File | null },
    info: { previewId: string; sourceBatch: string; reason: string },
    key: string,
  ) => {
    const data = upload(files.lines, files.curve)
    data.set(
      'request',
      new Blob([JSON.stringify({ expectedRev: p.lockRev, expectedHead: p.headEvent, ...info })], {
        type: 'application/json',
      }),
    )
    return write<unknown>(path(p.planId) + '/revisions', data, key)
  },
  transition: (p: GoalPlan, v: GoalVersion, cmd: keyof typeof verbs, key: string) =>
    write<unknown>(
      path(p.planId) + '/revisions/' + v.revision + '/' + cmd,
      { expectedRev: v.workflowRev, expectedHead: p.headEvent },
      key,
    ),
  copy: (p: GoalPlan, v: GoalVersion, kind: 'SET' | 'WITHDRAW', reason: string, key: string) =>
    write<unknown>(
      path(p.planId) + '/copies',
      { expectedRev: p.lockRev, expectedHead: p.headEvent, sourceRev: v.revision, kind, reason },
      key,
    ),
}
