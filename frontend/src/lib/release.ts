import { requestKey } from './reconciliation'
import type { Draft } from './ontology'
export const STATES = {
  DRAFT: '待校验',
  VALIDATING: '正在校验',
  FAILED: '校验失败',
  CANCELLED: '已取消',
  REVIEWABLE: '校验通过',
  SUBMITTED: '已提交',
  APPROVED: '待发布',
  REJECTED: '已退回',
  PUBLISHED: '已发布',
  STALE: '已过期',
}
export const MODES = { OFF: '关闭', SHADOW: '仅观察', ACTIVE: '启用定义解释' }
export const ACTIONS = {
  SUBMIT: '提交发布包',
  APPROVE: '通过审批',
  REJECT: '退回',
  PUBLISH: '确认发布包',
}
export type Mode = keyof typeof MODES
export interface Release {
  id: string
  rev: number
  state: keyof typeof STATES
  author: string
  submittedBy?: string
  reviewedBy?: string
  canReview: boolean
  baseVersion: number
  publishedVersion?: number
  validation?: string
  publishedAt?: string
  manifest: { members: { id: string; expectedRev: number }[]; refreshReferences: boolean }
}
export interface Validation {
  id: string
  state: string
  mode: 'COMPILE' | 'DATA'
  validUntil: string
  summary?: {
    assets: number
    affected: number
    verified: number
    compiled: number
    regressions: number
    review: number
    reason: string
    comparison: string
    changes: string[]
  }
}
type Setting = { revision: number; mode: Mode }
type Outcomes = {
  published: string
  through: string
  complete: boolean
  windows: {
    period: string
    cohort: string
    mode: string
    tasks: number
    clarified: number
    corrected: number
    resolved: number
    reviewed: number
    wrong: number
    unresolved: number
  }[]
}
export function releaseApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const base = '/api/v1/ontology'
  const post = <T>(path: string, data: unknown, key?: string) =>
    call<T>(base + path, {
      method: 'POST',
      body: JSON.stringify(data),
      headers: key ? { 'Idempotency-Key': key } : undefined,
    })
  return {
    list: () => call<Release[]>(base + '/releases'),
    mode: () => call<Setting>(base + '/mode'),
    switch: (mode: Mode, expectedRev: number) =>
      call<Setting>(base + '/mode', { method: 'PUT', body: JSON.stringify({ mode, expectedRev }) }),
    create: (drafts: Draft[], refreshReferences: boolean) =>
      post<Release>(
        '/bundles',
        { members: drafts.map((d) => ({ id: d.id, expectedRev: d.rev })), refreshReferences },
        requestKey(),
      ),
    check: (r: Release, data: boolean, observed?: string, ledger?: string, ledgerRev?: number) =>
      post<Validation>(
        '/releases/' + r.id + '/validate',
        { expectedRev: r.rev, mode: data ? 'DATA' : 'COMPILE', observed, ledger, ledgerRev },
        requestKey(),
      ),
    validation: (id: string) => call<Validation>(base + '/validations/' + id),
    cancel: (id: string) => post<Validation>('/validations/' + id + '/cancel', {}),
    decide: (r: Release, action: keyof typeof ACTIONS) =>
      post<Release>('/releases/' + r.id + '/decide', {
        expectedRev: r.rev,
        action,
        reason: action === 'REJECT' ? 'NEEDS_REVISION' : 'CONFIRMED',
      }),
    outcomes: (id: string) => call<Outcomes>(base + '/releases/' + id + '/outcomes'),
    restore: (d: Draft, sourceRev: number) =>
      post<Draft>('/assets/' + d.id + '/restore-draft', { expectedRev: d.rev, sourceRev }),
    review: (session: string, seq: number, correct: boolean) =>
      post<undefined>('/sample-reviews', { session, seq, correct }),
  }
}
