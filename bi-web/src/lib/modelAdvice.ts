import type { DatasetSpec, KeyPair, MetricSpec, Role } from './dataset'

export type SuggestedRelation = {
  id: string
  table: string
  role: string
  keys: KeyPair[]
  basis: string
  status: 'READY' | 'REVIEW' | 'BLOCKED'
  reason: string
  completed: boolean
  unique: boolean
  sampled: number
  matched: number
  nullRows: number
  elapsedMs: number
}
export type Advice = {
  signature: string
  kind: string
  grain: string
  grainBasis: string
  timeField?: string | null
  syncedAt?: string | null
  fields: {
    key: string
    name: string
    role: Role
    dimension?: string | null
    protectedField: boolean
    dataType: string
    nullable: boolean
    primaryPosition: number
    rename: boolean
    reason: string
  }[]
  metrics: MetricSpec[]
  relations: SuggestedRelation[]
  warnings: string[]
}

export function relationEvidence(r: SuggestedRelation) {
  if (!r.completed) return '未完成数据检查'
  if (!r.unique) return '目标键不唯一'
  if (!r.sampled) return '无主表样本'
  return (
    '目标键唯一 · 匹配 ' +
    r.matched +
    '/' +
    r.sampled +
    ' 行（' +
    ((100 * r.matched) / r.sampled).toFixed(1) +
    '%） · 空键 ' +
    r.nullRows +
    ' 行'
  )
}

export function suggestedChoices(plan: Advice, draft: DatasetSpec) {
  const ids: string[] = []
  if (!draft.grain.trim() && plan.grain) ids.push('grain')
  if (!draft.timeField && plan.timeField) ids.push('time')
  for (const f of plan.fields) if (f.rename && !f.protectedField) ids.push('field:' + f.key)
  for (const m of plan.metrics) if (m.unit) ids.push('metric:' + m.key)
  for (const r of plan.relations)
    if (
      r.status === 'READY' &&
      plan.relations.filter((item) => item.table === r.table).length === 1 &&
      r.completed &&
      r.unique &&
      r.sampled > 0 &&
      r.sampled === r.matched &&
      r.nullRows === 0
    )
      ids.push('join:' + r.id)
  return ids
}
