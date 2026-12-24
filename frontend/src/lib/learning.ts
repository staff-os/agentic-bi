import type { SemanticQuery } from './dashboard'
import type { Concept, Proposal } from './hints'

export type QueryDifferenceChangeKind =
  | 'DATASET_SWITCHED'
  | 'METRIC_REPLACED'
  | 'METRIC_ADDED'
  | 'METRIC_REMOVED'
  | 'DIMENSION_CHANGED'
  | 'FILTER_ADDED'
  | 'FILTER_REMOVED'
  | 'COMPARE_CHANGED'
  | 'TIME_CHANGED'

export type QueryDifferenceEntry = {
  kind: QueryDifferenceChangeKind
  fieldKey: string
  summary: string
}

export type QueryDifferenceSummary = {
  signature: string
  changes: QueryDifferenceEntry[]
}

export type QueryDifferencePattern = {
  signature: string
  datasetKey: string
  occurrences: number
  distinctUsers: number
  changes: QueryDifferenceEntry[]
  latestAt: string
}

export const changeKindLabels: Record<QueryDifferenceChangeKind, string> = {
  DATASET_SWITCHED: '切换数据集',
  METRIC_REPLACED: '替换指标',
  METRIC_ADDED: '新增指标',
  METRIC_REMOVED: '移除指标',
  DIMENSION_CHANGED: '调整分组维度',
  FILTER_ADDED: '补充过滤条件',
  FILTER_REMOVED: '移除过滤条件',
  COMPARE_CHANGED: '调整对比方式',
  TIME_CHANGED: '调整时间范围',
}

export function formatDifferenceEntry(entry: QueryDifferenceEntry): string {
  const label = changeKindLabels[entry.kind] ?? entry.kind
  return `${label}（${entry.summary}）`
}

export type CorrectionForm = {
  metrics: { key: string; name: string; unit: string; caliber: string }[]
  submitted: boolean
}
export type GapItem = {
  id: string
  category: string
  state: 'OBSERVE' | 'READY' | 'CONFLICT' | 'KNOWN' | 'REJECTED' | 'PROPOSED'
  sessions: number
  clarifications: number
  complaints: number
  corrections: number
  phrase: string
  metric: string
  metricName: string
  explanation: string
  suggestion?: Concept | null
  proposalId: string
}
export type Gaps = { base: number; windowDays: number; truncated: boolean; items: GapItem[] }
export const labels: Record<GapItem['state'], string> = {
  OBSERVE: '待核实',
  READY: '可生成草稿',
  CONFLICT: '纠正冲突',
  KNOWN: '已有规则',
  REJECTED: '已驳回',
  PROPOSED: '已有提案',
}
export const reasons: Record<string, string> = {
  repeat: '重复澄清',
  metric: '指标不符',
  time: '时间条件',
  filter: '筛选条件',
  number: '数据核查',
  execution: '执行异常',
  grain: '粒度冲突',
  permission: '权限核查',
  missing: '目录缺失',
  other: '其他反馈',
  meaning: '业务词义',
}
export function eligible(item: GapItem) {
  return item.state === 'READY' && !!item.suggestion && item.corrections > 0
}
export function learningApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const path = (id: string, seq: number) =>
    '/api/v1/sessions/' + encodeURIComponent(id) + '/events/' + seq + '/correction'
  const root = '/api/v1/semantic/knowledge-gaps'
  return {
    form: (id: string, seq: number) => call<CorrectionForm>(path(id, seq)),
    correct: (id: string, seq: number, phrase: string, metric: string, consent: boolean) =>
      call<undefined>(path(id, seq), {
        method: 'PUT',
        body: JSON.stringify({ phrase, metric, consent }),
      }),
    withdraw: (id: string, seq: number) => call<undefined>(path(id, seq), { method: 'DELETE' }),
    list: () => call<Gaps>(root),
    adopt: (id: string, base: number) =>
      call<Proposal>(root + '/' + encodeURIComponent(id) + '/adopt', {
        method: 'POST',
        body: JSON.stringify({ base }),
      }),
    recordQueryDifference: (payload: {
      sessionId?: string
      datasetKey?: string
      original: SemanticQuery
      edited: SemanticQuery
    }) =>
      call<QueryDifferenceSummary>('/api/v1/semantic/query-differences', {
        method: 'POST',
        body: JSON.stringify(payload),
      }),
    listQueryDifferences: (days = 90, limit = 30) =>
      call<QueryDifferencePattern[]>(
        `/api/v1/semantic/query-differences?days=${days}&limit=${limit}`,
      ),
  }
}
