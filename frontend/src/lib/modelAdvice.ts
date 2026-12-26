import { OP_LABEL, type DatasetSpec, type KeyPair, type MetricSpec, type Role } from './dataset'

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

/** 指标建议沿用服务端给出的聚合，文件来源须逐项确认。 */
export function suggestedMetricLabel(m: MetricSpec) {
  const aggregate = m.aggregation
    ? m.aggregation.function + '(' + m.aggregation.field + ')'
    : '待确认计算方式'
  return m.name + ' · ' + aggregate + ' · ' + (m.unit || '单位待核实')
}

export function suggestedChoices(plan: Advice, draft: DatasetSpec) {
  const ids: string[] = []
  if (!draft.grain.trim() && plan.grain) ids.push('grain')
  if (!draft.timeField && plan.timeField) ids.push('time')
  for (const f of plan.fields) if (f.rename && !f.protectedField) ids.push('field:' + f.key)
  for (const m of plan.metrics) if (m.unit && !m.fileEvidence) ids.push('metric:' + m.key)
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
  adoptedJoins: string[]
  adoptedMetrics: string[]
  /** 写成「指标:列」 */
  adoptedFilters: string[]
  /** 采纳后需要核对的事项 */
  notes: string[]
  sourceSqlHash: string
}

/** 勾选的规则。计算字段和指标用别名，关联和过滤条件用指纹。 */
export type RuleSelection = {
  cases: string[]
  joins: string[]
  metrics: string[]
  filters: string[]
  /** 过滤条件加入草稿中的哪些指标 */
  filterMetrics: string[]
}

export const noRules: RuleSelection = {
  cases: [],
  joins: [],
  metrics: [],
  filters: [],
  filterMetrics: [],
}

/** 默认勾选除过滤条件以外的规则：指标会自动带上全部条件。 */
export function suggestedRules(rules: ExtractedSqlRules): RuleSelection {
  return {
    ...noRules,
    cases: rules.caseGroups.map((g) => g.targetAlias),
    joins: rules.joins.map((j) => j.nodeFingerprint),
    metrics: rules.metricFormulas.map((m) => m.targetAlias),
  }
}

export function formatFilterRule(f: ExtractedSqlRules['filters'][number]): string {
  const op = f.operator === 'is_not_null' ? '不为空' : (OP_LABEL[f.operator] ?? f.operator)
  return [f.columnName, op, f.values.join(', ')].filter(Boolean).join(' ')
}

export function formatMetricRule(m: ExtractedSqlRules['metricFormulas'][number]): string {
  const body = m.denominatorSql
    ? `${m.expressionSql} / ${m.denominatorSql}`
    : `${m.aggregation}(${m.expressionSql})`
  return `${m.targetAlias}: ${body}`
}

export function adoptionSummary(res: AdoptRulesResponse): string {
  const parts = (
    [
      ['条关联', res.adoptedJoins],
      ['个计算字段', res.adoptedFields],
      ['个指标', res.adoptedMetrics],
      ['个过滤条件', res.adoptedFilters],
    ] as const
  )
    .filter(([, names]) => names.length > 0)
    .map(([unit, names]) => `${names.length} ${unit}（${names.join('、')}）`)
  return parts.length
    ? `已加入当前草稿，尚未保存：${parts.join('，')}。请核对名称和单位。`
    : '草稿中已有这些规则，没有变化。'
}

export type DriftedRule = {
  /** 计算字段、关联、指标或过滤条件 */
  kind: string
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
  const names = report.driftedRules.map((d) => `${d.kind} ${d.fieldKey}`).join('、')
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
