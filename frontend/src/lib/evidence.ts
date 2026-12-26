import type { FilterNode, SemanticQuery } from './dashboard'
import type { QueryQuality } from './quality'
import type { QueryLineage, QueryResult } from './types'

export interface Basis {
  id: string
  kind: string
  executedAt?: string | null
  servedAt: string
  cached: boolean
  traces: QueryLineage[]
  original?: SemanticQuery | null
  truncated: boolean
  checked?: QueryQuality | null
  current?: QueryQuality | null
  differences: string[]
  canRecheck: boolean
  limitation: string
}
export interface Rechecked {
  basis: Basis
  result: QueryResult
}
const changes: Record<string, string> = {
  CALIBER_CHANGED: '指标口径已变化',
  DATA_SIGNAL_CHANGED: '数据版本标记已变化，无法仅凭标记确认数值变化的原因',
  CHECK_CHANGED: '检查记录、范围或策略已变化',
  INCOMPLETE: '计算结果可能未取全，不能断言完整结果一致',
  UNEXPLAINED: '预览结果存在未解释的变化',
  ACCESS_CHANGED: '访问范围已变化',
}
export const describeChange = (key: string) => changes[key] ?? '需要人工核对'
export function describeFilter(f: FilterNode, names: Map<string, string>): string {
  if (f.and || f.or) {
    const children = f.and ?? f.or ?? []
    return (
      '（' +
      children.map((item) => describeFilter(item, names)).join(f.and ? ' 且 ' : ' 或 ') +
      '）'
    )
  }
  const operations: Record<string, string> = {
    eq: '等于',
    ne: '不等于',
    in: '属于',
    not_in: '不属于',
    lt: '小于',
    gt: '大于',
    lte: '不大于',
    gte: '不小于',
    between: '介于',
    is_null: '为空',
  }
  const op = f.op ?? ''
  const value = Array.isArray(f.value) ? f.value.join('、') : String(f.value ?? '')
  return [names.get(f.field ?? '') ?? f.field, operations[op] ?? op, value]
    .filter(Boolean)
    .join(' ')
}
