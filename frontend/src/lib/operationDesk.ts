import { call } from './api'

export const filters = {
  ALL: '全部操作',
  OPEN: '待处理',
  IMPACTED: '受影响',
  FEEDBACK: '收到差评',
  REVIEW: '可复核',
  PENDING: '待复核',
  WRONG: '已核实错查',
  CLARIFY: '澄清',
  LATE: '超时',
  BLOCKED: '已阻断',
  FALLBACK: '模型回退',
  UNKNOWN: '未确认展示',
  FAILED: '处理或展示失败',
} as const
export type Filter = keyof typeof filters
export type Mark = {
  revision: number
  decision: string
  basis: string
  mine: boolean
  at: string | null
}
export type DeskRow = {
  id: string
  at: string
  entry: string
  intent: string
  version: number
  status: string
  outcome: string
  reason: string
  elapsedMs: number
  delivery: string
  fallback: boolean
  edited: boolean
  truncated: boolean
  negative: boolean
  eligible: boolean
  late: boolean
  issue: string
  review: Mark
  handling: Mark
}
export type SummaryCounts = Record<
  | 'total'
  | 'accepted'
  | 'dispatchFailures'
  | 'due'
  | 'onTime'
  | 'stopped'
  | 'pending'
  | 'failed'
  | 'late'
  | 'saved'
  | 'rendered'
  | 'displayFailed'
  | 'unknown'
  | 'recovery'
  | 'timed'
  | 'direct'
  | 'questions'
  | 'clarified'
  | 'edited'
  | 'blocked'
  | 'fallback'
  | 'negative'
  | 'eligible'
  | 'reviewed'
  | 'wrong'
  | 'insufficient'
  | 'affected'
  | 'open'
  | 'unlinked'
  | 'missingProjection'
  | 'missingTerminal'
  | 'legacy',
  number
> & { p95Ms: number | null }
export type DeskSegment = { key: string; counts: SummaryCounts }
export type DeskOverview = {
  from: string
  until: string
  hours: number
  limited: boolean
  invalid: number
  current: SummaryCounts
  previous: SummaryCounts | null
  trend: { from: string; total: number; affected: number; rendered: number; clarified: number }[]
  routes: DeskSegment[]
  versions: DeskSegment[]
  intents: DeskSegment[]
  clarifications: Record<string, number>
  incidents: { cause: string; affected: number; open: number; since: string; example: string }[]
  resolution: {
    mature: number
    solved: number
    waiting: number
    unanswered: number
    other: number
    unmapped: number
  }
  matched: number
  page: number
  items: DeskRow[]
}

export function percent(part: number, total: number) {
  if (!total) return '—'
  const rate = (part / total) * 100
  if (part > 0 && rate < 0.1) return '<0.1%'
  if (part < total && rate >= 99.95) return '>99.9%'
  return rate.toLocaleString('zh-CN', { maximumFractionDigits: 1 }) + '%'
}

export function comparison(part: number, total: number, before: number, base: number) {
  if (!total || !base) return '无可比数据'
  const diff = Math.round((part / total - before / base) * 1000) / 10
  return diff === 0 ? '与上期持平' : (diff > 0 ? '较上期 +' : '较上期 ') + diff + ' 个百分点'
}

export const deskApi = {
  load: (hours: number, filter: Filter, page: number, signal: AbortSignal) =>
    call<DeskOverview>(
      `/api/v1/diagnostics/overview?hours=${hours}&filter=${filter}&page=${page}`,
      { signal, cache: 'no-store' },
    ),
  followup: (id: string, revision: number, decision: string, basis: string) =>
    call<undefined>(`/api/v1/diagnostics/operations/${encodeURIComponent(id)}/followup`, {
      method: 'POST',
      body: JSON.stringify({ revision, decision, basis }),
    }),
}
