import { call } from './api'

export interface DataHealthRow {
  key: string
  name: string
  freshness: string
  latest?: string | null
  expected?: string | null
  verifiedAt?: string | null
  syncedAt?: string | null
  syncState?: string | null
  refreshedAt?: string | null
  policyVersion: number
  policyAt?: string | null
  ruleVersion: number
  checkedAt?: string | null
  fromDay: string
  throughDay: string
  outcome: string
  coverage: string
  checkedDays?: number | null
  requestedDays?: number | null
  held: boolean
  incomplete: boolean
}

export interface DataHealthReport {
  since: string
  until: string
  businessDay: string
  datasets: DataHealthRow[]
  transitions: {
    key: string
    name: string
    previous?: number | null
    next: number
    current: number
    rollback: boolean
    changedAt: string
  }[]
  balances: {
    createdAt: string
    version: number
    state: string
    different?: number | null
    missing?: number | null
    uncertain?: number | null
  }[]
  boards: {
    key: string
    name: string
    version: number
    kind: string
    batches: number
    requests: number
    partial: number
    unsuccessful: number
    errors: number
    cancelled: number
    timeouts: number
    denied: number
    firstMs?: number | null
    lastMs: number
    slowestMs: number
    latest: string
  }[]
}

export function dataHealth(hours: number, signal: AbortSignal) {
  return call<DataHealthReport>('/api/v1/diagnostics/data-health?hours=' + hours, {
    signal,
    cache: 'no-store',
  })
}

export function needsReview(item: DataHealthRow) {
  return (
    item.held ||
    item.freshness !== 'FRESH' ||
    item.coverage !== 'FULL' ||
    item.outcome !== 'PASS' ||
    item.syncState === 'FAILED'
  )
}

export function qualityRange(item: DataHealthRow) {
  if (item.incomplete) return '尚未完成'
  if (item.checkedDays != null && item.requestedDays != null)
    return item.checkedDays + ' / ' + item.requestedDays + ' 天'
  return (
    (
      { NONE: '未覆盖', UNKNOWN: '覆盖未知', FULL: '全表覆盖', PARTIAL: '部分覆盖' } as Record<
        string,
        string
      >
    )[item.coverage] ?? '覆盖未知'
  )
}

// 仅以引用识别本页筛选是否变化，批次是独立随机数，不拼接筛选条件或用户身份。
export class WidgetBatches {
  private inputs: unknown[] = []
  private batch?: string
  next(...inputs: unknown[]) {
    if (
      this.batch &&
      this.inputs.length === inputs.length &&
      this.inputs.every((x, i) => Object.is(x, inputs[i]))
    )
      return this.batch
    this.inputs = inputs
    try {
      this.batch = Array.from(crypto.getRandomValues(new Uint8Array(16)), (n) =>
        n.toString(16).padStart(2, '0'),
      ).join('')
    } catch {
      this.batch = undefined
    }
    return this.batch
  }
}
