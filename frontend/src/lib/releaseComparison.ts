import { call } from './api'
import type { SummaryCounts } from './operationDesk'

export interface BuildRef {
  version: string
  rollout: string
  digest: string
}
export type ReleaseMetrics = {
  counts: SummaryCounts
  completedSamples: number
  serverP95ms: number | null
  missingSignals: number
}
export interface ReleaseSlice {
  build: BuildRef
  first: string
  last: string
  overall: ReleaseMetrics
  standard: ReleaseMetrics
  analysis: ReleaseMetrics
}
export type ReleaseReport = {
  current: BuildRef | null
  from: string
  until: string
  limited: boolean
  invalid: number
  unattributed: number
  versions: number
  releases: ReleaseSlice[]
}
export function loadReleases(hours: number, signal: AbortSignal) {
  return call<ReleaseReport>('/api/v1/diagnostics/releases?hours=' + hours, {
    signal,
    cache: 'no-store',
  })
}
export function buildName(build: BuildRef) {
  return [build.version || '未标记', build.rollout, build.digest && build.digest.slice(0, 12)]
    .filter(Boolean)
    .join(' · ')
}
export function sameBuild(a: BuildRef, b: BuildRef | null) {
  return !!b && a.version === b.version && a.rollout === b.rollout && a.digest === b.digest
}
type Grade = {
  build: string
  passed: number
  wrong: number
  access: number
  review: number
  gaps: number
}
type Difference = { regressions: number; improvements: number; newWrong: number; drift: number }
export type ReleaseCheck = {
  schema: 'ReleaseCheck/v1'
  exercise: true
  pack: string
  snapshot: string
  mode: 'OFF' | 'SHADOW' | 'ACTIVE'
  total: number
  baseline: Grade
  candidate: Grade
  change: Difference
  rollback?: Grade
  restore?: Difference
}
function check(condition: unknown): asserts condition {
  if (!condition) throw new Error('对照摘要字段不完整或相互矛盾，请重新核验冻结材料。')
}
function digest(x: unknown) {
  return typeof x === 'string' && /^[a-f0-9]{64}$/.test(x)
}
function validNumber(v: number, total: number) {
  return Number.isSafeInteger(v) && v >= 0 && v <= total
}
function grade(x: Grade, n: number) {
  check(
    x &&
      digest(x.build) &&
      [x.passed, x.wrong, x.access, x.review, x.gaps].every((v) => validNumber(v, n)),
  )
  check(x.wrong <= n - x.passed && x.access <= n - x.passed && x.review <= n - x.passed)
}
function pair(a: Grade, b: Grade, x: Difference, n: number) {
  check(x && [x.regressions, x.improvements, x.newWrong, x.drift].every((k) => validNumber(k, n)))
  check(
    a.passed - x.regressions + x.improvements === b.passed &&
      x.regressions <= a.passed &&
      x.improvements <= n - a.passed,
  )
  check(
    x.newWrong <= b.wrong &&
      x.newWrong >= b.wrong - a.wrong &&
      x.drift >= Math.max(x.newWrong, x.regressions + x.improvements),
  )
}
// 摘要仅留在当前页面，不发送文件内容，也不能成为启用自动化的凭据。
export function parseReleaseCheck(body: string): ReleaseCheck {
  check(body.length <= 32768)
  const r = JSON.parse(body) as ReleaseCheck
  check(
    r &&
      r.schema === 'ReleaseCheck/v1' &&
      r.exercise === true &&
      digest(r.pack) &&
      digest(r.snapshot) &&
      ['OFF', 'ACTIVE', 'SHADOW'].includes(r.mode) &&
      validNumber(r.total, 100000) &&
      r.total > 0,
  )
  grade(r.baseline, r.total)
  grade(r.candidate, r.total)
  check(r.baseline.build !== r.candidate.build)
  pair(r.baseline, r.candidate, r.change, r.total)
  if (r.rollback !== undefined || r.restore !== undefined) {
    check(r.rollback && r.restore)
    grade(r.rollback, r.total)
    check(r.rollback.build === r.baseline.build)
    pair(r.baseline, r.rollback, r.restore, r.total)
  }
  return r
}
export function assessment(r: ReleaseCheck) {
  if (r.candidate.wrong || r.candidate.access || r.change.regressions || r.change.newWrong)
    return '存在回退或风险，暂停扩大范围'
  if (
    r.candidate.passed !== r.total ||
    r.candidate.gaps ||
    r.baseline.passed !== r.total ||
    r.baseline.gaps ||
    r.change.drift
  )
    return '证据不完整或发生变化，需复核'
  if (!r.rollback || !r.restore) return '尚未核对回滚'
  if (r.rollback.passed !== r.total || r.rollback.gaps || r.restore.drift)
    return '回滚未恢复基线，需复核'
  return '本次演练未发现回退'
}
