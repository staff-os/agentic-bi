import { STATES, type ReconciliationWorkspace } from './reconciliation'
export const planStates = {
  QUEUED: '等待分析',
  RUNNING: '正在分析',
  READY: '待确认',
  APPLYING: '创建中',
  COMPLETED: '已创建',
  PARTIAL: '部分完成',
  CANCELLED: '已取消',
  TIMED_OUT: '超出预算',
  FAILED: '任务失败',
  INTERRUPTED: '任务中断',
  STALE: '目录已变化',
}
export const tableRoles = {
  FACT: '事实表',
  SNAPSHOT: '快照表',
  DIMENSION: '维度表',
  HISTORY: '历史表',
  BRIDGE: '桥接表',
  UNKNOWN: '角色待定',
}
export const candidateStates = {
  READY: '可创建',
  REVIEW: '待核实',
  BLOCKED: '已阻止',
  REFERENCE: '仅作参考',
}
type Named = { key: string; name: string }
export interface PlanCatalog {
  revision: string
  truncated: boolean
  tables: string[]
  domains: Named[]
  maxTables: number
  maxProbes: number
  references?: (Named & { domain: string })[]
}
export interface PlanRequest {
  dataSource: string
  domain: string
  revision: string
  tables: string[]
  probe: boolean
  goals: string[]
  references?: string[]
  budgetSeconds: number
}
export interface Candidate extends Named {
  table: string
  role: keyof typeof tableRoles
  status: keyof typeof candidateStates
  grain: string
  timeField: string | null
  metrics: string[]
  dimensions: string[]
  relations: string[]
  terms?: { kind: string; name: string; alias: string; basis: string }[]
  evidence: string[]
  warnings: string[]
  goals: string[]
  signature: string
}
export interface ModelingPlan extends PlanRequest {
  id: string
  signature: string
  state: keyof typeof planStates
  total: number
  completed: number
  createdAt: string
  message: string
  candidates: Candidate[]
  results: { key: string; status: 'CREATED' | 'FAILED'; message: string }[]
}
export function running(state: ModelingPlan['state']) {
  return ['QUEUED', 'RUNNING', 'APPLYING'].includes(state)
}
export function resumable(state: ModelingPlan['state']) {
  return ['CANCELLED', 'TIMED_OUT', 'INTERRUPTED', 'FAILED'].includes(state)
}
export function limitTables(catalog: PlanCatalog, probe: boolean) {
  return probe ? Math.min(catalog.maxTables, catalog.maxProbes) : catalog.maxTables
}
export function issue(catalog: PlanCatalog, request: PlanRequest, all: boolean) {
  if (!catalog.domains.some((d) => d.key === request.domain)) return '请选择可用的业务域'
  if (catalog.revision !== request.revision) return '目录已更新，请重新选择表'
  if (all && catalog.truncated) return '目录不完整，请手动选择分析范围'
  const count = all ? catalog.tables.length : request.tables.length
  if (!count) return '请至少选择一张表'
  const limit = limitTables(catalog, request.probe)
  if (count > limit) return '当前模式最多分析 ' + limit + ' 张表，请缩小范围'
  if (
    !Number.isInteger(request.budgetSeconds) ||
    request.budgetSeconds < 5 ||
    request.budgetSeconds > 120
  )
    return '时间预算应为 5 到 120 之间的整数秒'
  if (request.goals.length > 8 || request.goals.some((g) => g.length > 80))
    return '最多填写 8 个目标，每个不超过 80 字'
  const refs = request.references ?? []
  if (
    refs.length > 8 ||
    refs.some((k) => !catalog.references?.some((r) => r.domain === request.domain && r.key === k))
  )
    return '只能引用当前业务域内的已发布口径，最多 8 项'
  return ''
}

/** 仅允许确认当前版本未成功创建的候选，不能用客户端勾选覆盖服务端的阻止结论。 */
export function creatable(plan: ModelingPlan) {
  if (!plan.signature || !['READY', 'PARTIAL'].includes(plan.state)) return []
  const created = new Set(plan.results.filter((r) => r.status === 'CREATED').map((r) => r.key))
  return plan.candidates.filter((c) => c.status === 'READY' && !created.has(c.key))
}

export function modelingApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const base = '/api/v1/modeling/plans'
  const one = (id: string) => base + '/' + encodeURIComponent(id)
  const post = (url: string, body: unknown) =>
    call<ModelingPlan>(url, { method: 'POST', body: JSON.stringify(body) })
  return {
    catalog: (dataSource: string, signal: AbortSignal) =>
      call<PlanCatalog>('/api/v1/modeling/catalog?dataSource=' + encodeURIComponent(dataSource), {
        signal,
      }),
    recent: (signal: AbortSignal) => call<ModelingPlan[]>(base, { signal }),
    start: (query: PlanRequest, requestId: string) => post(base, { ...query, requestId }),
    get: (id: string, signal?: AbortSignal) => call<ModelingPlan>(one(id), { signal }),
    cancel: (id: string) => post(one(id) + '/cancel', {}),
    resume: (id: string) => post(one(id) + '/resume', {}),
    apply: (plan: ModelingPlan, keys: string[]) =>
      post(one(plan.id) + '/apply', { keys, signature: plan.signature }),
  }
}

// 只展示当前仍有权限且已冻结版本的历史对账，同名字段或另一次执行的结果不用于判断当前草稿。
export function planBalances(data: ReconciliationWorkspace, keys: string[]) {
  const metrics = new Map(
    data.definitions.metrics.filter((m) => keys.includes(m.dataset)).map((m) => [m.key, m]),
  )
  return data.definitions.specs.flatMap((spec) => {
    const metric = metrics.get(spec.definition.metric)
    if (!metric || !spec.current || spec.state !== 'FROZEN') return []
    const run = data.runs
      .filter((r) => r.specId === spec.id && r.rev === spec.rev)
      .sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt))[0]
    if (!run) return []
    return [
      {
        id: run.id,
        label: metric.datasetName + ' · ' + metric.name + ' · ' + spec.definition.period,
        state: STATES[run.state],
        at: run.createdAt,
      },
    ]
  })
}
