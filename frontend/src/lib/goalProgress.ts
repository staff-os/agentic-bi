import { call } from './api'
import type { Widget } from './dashboard'

export type GoalMode = 'CURRENT' | 'ORIGINAL' | 'BOTH' | 'AS_OF'
export interface ProgressRequest {
  planId: string
  orgId: string
  throughDate?: string
  selectors: { type: Exclude<GoalMode, 'BOTH'>; asOf?: string }[]
}
export interface ProgressRow {
  selector: string
  revision?: number | null
  effectiveAt?: string | null
  state: string
  riskCodes: string[]
  automaticAllowed: boolean
  actual: string | null
  target: string | null
  variance: string | null
  remaining: string | null
  excess: string | null
  attainment: string | null
  plannedToDate: string | null
  paceVariance: string | null
  pace: string | null
}
export interface ProgressResult {
  planId: string
  orgId: string
  throughDate?: string | null
  dataThrough?: string | null
  unit: string
  observedAt: string
  evidence: {
    caliberId: string
    quality: string
    coverage: string
    reconciliation: string
    orgRev: string
  }
  rows: ProgressRow[]
}
export interface ProgressView {
  month: string
  metricName: string
  orgId: string
  result: ProgressResult
}

export function progressRequest(
  planId: string,
  orgId: string,
  mode: GoalMode,
  date: string,
  at: string,
): ProgressRequest {
  if (!orgId) throw new Error('请选择组织')
  if (mode === 'AS_OF' && !at) throw new Error('请选择计划历史时点')
  const selectors: ProgressRequest['selectors'] =
    mode === 'BOTH'
      ? [{ type: 'ORIGINAL' }, { type: 'CURRENT' }]
      : mode === 'AS_OF'
        ? [{ type: mode, asOf: new Date(at).toISOString() }]
        : [{ type: mode }]
  return { planId, orgId, selectors, ...(date ? { throughDate: date } : {}) }
}
export function amount(n: string | null | undefined) {
  if (n == null) return '—'
  const [integer = '', decimal] = n.split('.')
  return integer.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (decimal ? '.' + decimal : '')
}
export function percent(n: string | null) {
  if (n == null) return '—'
  const [whole = '0', fraction = ''] = n.replace(/^-/, '').split('.')
  const basis = (BigInt(whole + fraction.padEnd(6, '0')) + 50n) / 100n
  return (
    (n.startsWith('-') && basis !== 0n ? '-' : '') +
    String(basis / 100n) +
    '.' +
    String(basis % 100n).padStart(2, '0') +
    '%'
  )
}
export function goalWidget(goalRef: string): Widget {
  return {
    kind: 'goalProgress',
    id: 'new',
    title: '经营目标进度',
    goalRef,
    layout: { w: 12, h: 'L' },
    followTime: false,
    linkage: false,
  }
}
export function progressPost<T>(path: string, body: unknown) {
  return call<T>('/api/v1/goals/' + path, { method: 'POST', body: JSON.stringify(body) })
}
export function progressRead(request: ProgressRequest) {
  return progressPost<ProgressResult>('progress', request)
}
export function progressById(id: string) {
  return progressPost<ProgressView>('references/' + encodeURIComponent(id) + '/progress', {})
}
