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

export type ProfileValueCount = {
  value: string
  rows: number
}

export type FieldValueProfile = {
  tenant: string
  dataSource: string
  tableName: string
  columnName: string
  dataType: string
  protectedColumn: boolean
  sampledRows: number
  nullCount: number
  distinctCount: number
  minValue?: string | null
  maxValue?: string | null
  topValues: ProfileValueCount[]
  fallbackCodes: ProfileValueCount[]
  profiledAt: string
}

export type ExtractedSqlRules = {
  sourceSqlHash: string
  caseGroups: {
    targetAlias: string
    branches: {
      branchOrder: number
      conditionSql: string
      actionSql: string
      branchFingerprint: string
    }[]
    elseActionSql?: string | null
    nodeFingerprint: string
  }[]
  filters: {
    tableAlias: string
    columnName: string
    operator: string
    values: string[]
    nodeFingerprint: string
  }[]
  joins: {
    leftTable: string
    rightTable: string
    leftColumns: string[]
    rightColumns: string[]
    joinType: string
    nodeFingerprint: string
  }[]
  metricFormulas: {
    targetAlias: string
    aggregation: string
    expressionSql: string
    denominatorSql?: string | null
    inlineFilterFingerprints: string[]
    nodeFingerprint: string
  }[]
  skippedReasons: string[]
}

export type RuleSuggestionResponse = {
  datasetKey: string
  sourceReference: string
  rules: ExtractedSqlRules
  rejected: {
    kind: string
    target: string
    gate: string
    reason: string
  }[]
}

export type AdoptRulesResponse = {
  draft: DatasetSpec
  adoptedFields: string[]
  sourceSqlHash: string
}

export type DriftedRule = {
  fieldKey: string
  sourceReference: string
  recordedSqlHash: string
  currentSqlHash: string
  extractedAt: string
}

export type RuleDriftReport = {
  datasetKey: string
  hasDrift: boolean
  currentSqlHash?: string | null
  trackedRules: number
  driftedRules: DriftedRule[]
}

export function formatDriftSummary(report: RuleDriftReport): string {
  if (!report.hasDrift || !report.driftedRules.length) return ''
  const names = report.driftedRules.map((d) => d.fieldKey).join('、')
  return `检测到 ${report.driftedRules.length} 条已采纳规则的上游 SQL 指纹已漂移（${names}），建议重新核对。`
}

export function formatNullRate(profile: FieldValueProfile): string {
  if (!profile.sampledRows) return '0.0%'
  return ((100 * profile.nullCount) / profile.sampledRows).toFixed(1) + '%'
}

export function formatFallbackSummary(profile: FieldValueProfile): string {
  if (profile.protectedColumn) return '敏感列已保护（仅统计计数）'
  if (!profile.fallbackCodes.length) return ''
  const parts = profile.fallbackCodes.slice(0, 3).map((item) => {
    const label = item.value === '' ? '<空串>' : item.value
    if (profile.sampledRows > 0) {
      return `${label}（${((100 * item.rows) / profile.sampledRows).toFixed(1)}%）`
    }
    return label
  })
  return '含兜底值：' + parts.join('、')
}

export function countExtractedRules(rules: ExtractedSqlRules): number {
  return (
    rules.caseGroups.length +
    rules.filters.length +
    rules.joins.length +
    rules.metricFormulas.length
  )
}
