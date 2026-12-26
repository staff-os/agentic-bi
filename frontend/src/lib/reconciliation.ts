export interface SourceMetric {
  key: string
  name: string
  dataset: string
  datasetName: string
  groups: string[]
  unit: string
  kind: 'DEMO' | 'FILE' | 'SNAPSHOT'
  revision: number
}

export interface Reconciliation {
  metric: string
  controlDataset: string
  controlMetric: string
  groupKey: string | null
  controlKey: string | null
  period: string
  unit: string
  scale: number
  rounding: 'HALF_UP' | 'HALF_EVEN' | 'DOWN'
  scopeRef: 'ALL' | 'PARTITION'
  batch: string
}
export interface FrozenSpec {
  id: string
  rev: number
  owner: string
  definition: Reconciliation
  state: 'DRAFT' | 'FROZEN'
  frozenBy?: string | null
  attestation?: string | null
  canFreeze: boolean
  current: boolean
}
export const STATES = {
  QUEUED: '排队中',
  RUNNING: '核对中',
  MATCHED: '核对一致',
  MISMATCH: '存在差异',
  REVIEW_REQUIRED: '待复核',
  FAILED: '执行失败',
  CANCELLED: '已取消',
}
export const REASONS: Record<string, string> = {
  MISSING_CONTROL: '缺控制数',
  MISSING_ACTUAL: '缺实际数',
  DIFFERENT: '金额不同',
  UNKNOWN: '数值为空',
  MATCHED: '一致',
  INVALID_KEY: '分组键为空或编码格式不一致',
  DUPLICATE_KEY: '发现重复分组键',
  MISSING_TOTAL: '缺少独立总计',
  INCOMPLETE_BALANCE: '分组存在空值或汇总无法与总计核平',
  VERSION_MOVED: '源文件或口径已变更',
  ACCESS_CHANGED: '执行期间权限变化',
  TRUNCATED: '超出可完整读取的行数',
  QUALITY_HOLD: '数据质量未满足要求',
  MISSING_ROWS: '本期没有可用记录',
  SCOPE_UNPROVEN: '两侧组织范围无法核实',
  UNSAFE_KEY: '分组键必须为未替换、未脱敏的原始文本编码',
  EXECUTION_FAILED: '取数失败，请稍后重试',
  ACCESS_OR_VERSION_CHANGED: '权限或版本已变化',
  LEASE_EXPIRED: '任务超过重试次数',
  TIMEOUT: '取数超时',
  RESERVED_KEY: '实际数据不能使用保留的总计标识',
  MISSING_KEY: '无法读取分组键',
  CONTROL_NOT_INDEPENDENT: '控制数应来自另一份独立上传的文件',
  UNIT_MISMATCH: '两侧单位不同',
}
export interface ReconciliationRun {
  id: string
  specId: string
  rev: number
  state: keyof typeof STATES
  attempt: number
  reason?: string | null
  counts?: {
    matched: number
    different: number
    missingActual: number
    missingControl: number
    unknown: number
    totalMatches: boolean
    complete: boolean
  } | null
  details: {
    code: string
    actual: string | null
    expected: string | null
    delta: string | null
    reason: string
  }[]
  createdAt: string
}
export interface ReconciliationWorkspace {
  definitions: { specs: FrozenSpec[]; metrics: SourceMetric[]; reviewer: boolean }
  runs: ReconciliationRun[]
}
export function requestKey() {
  return Array.from(globalThis.crypto.getRandomValues(new Uint32Array(4)), (v) =>
    v.toString(16).padStart(8, '0'),
  ).join('')
}
export function reconciliationApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const base = '/api/v1/reconciliations'
  const run = '/api/v1/reconciliation-runs/'
  const post = <T>(path: string, value: unknown, key?: string) =>
    call<T>(path, {
      method: 'POST',
      body: JSON.stringify(value),
      headers: key ? { 'Idempotency-Key': key } : undefined,
    })
  return {
    workspace: () => call<ReconciliationWorkspace>(base),
    save: (definition: Reconciliation, previous?: FrozenSpec) =>
      previous
        ? post<FrozenSpec>(base + '/' + previous.id + '/revisions', {
            expectedRev: previous.rev,
            definition,
          })
        : post<FrozenSpec>(base, definition),
    freeze: (spec: FrozenSpec, sourceAttestation: string) =>
      post<FrozenSpec>(base + '/' + spec.id + '/freeze', {
        expectedRev: spec.rev,
        sourceAttestation,
      }),
    start: (spec: FrozenSpec, key: string) =>
      post<ReconciliationRun>(base + '/' + spec.id + '/runs', { rev: spec.rev }, key),
    read: (id: string) => call<ReconciliationRun>(run + encodeURIComponent(id)),
    cancel: (r: ReconciliationRun) =>
      post<ReconciliationRun>(run + r.id + '/cancel', { expectedAttempt: r.attempt }),
  }
}
export function pending(r: ReconciliationRun) {
  return r.state === 'RUNNING' || r.state === 'QUEUED'
}
export function reconcileSummary(r: ReconciliationRun) {
  const c = r.counts
  const reason = r.reason ? (REASONS[r.reason] ?? '请核对数据与版本') : ''
  if (!c) return reason || STATES[r.state]
  return [
    c.totalMatches ? '总计相同' : '总计不一致或未核实',
    '分组相同 ' + c.matched + '，金额不同 ' + c.different,
    '缺实际 ' + c.missingActual + '，缺控制 ' + c.missingControl + '，待核实 ' + c.unknown,
    reason,
  ]
    .filter(Boolean)
    .join(' · ')
}
