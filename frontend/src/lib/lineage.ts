import { isQuestionFile } from './questionFiles'
import type { FieldTrace, MetricTrace, QueryLineage, StepLineage } from './types'

/** 只从这一轮的结果还原文件口径。即使文件过期或重新配置，历史回答仍沿用当时的指标。 */
export function caliberSummary(lineage: QueryLineage | null) {
  if (!lineage?.datasets.some(isQuestionFile)) {
    return { file: false, text: lineage?.calibers.join('、') ?? '' }
  }

  // 平均、最大和最小等已在指标名中。只有血缘确认按此指标求和时才补充求和说明。
  const sums = new Set(
    lineage.fields?.flatMap((f) =>
      f.role === 'METRIC' && f.operation === '求和' ? (f.metricKeys ?? []) : [],
    ),
  )
  const labels = lineage.metrics?.map((metric) =>
    sums.has(metric.key) ? metric.name + '（求和）' : metric.name,
  )
  return { file: true, text: labels?.join('、') || '文件统计' }
}

const COMPARE_LABELS: Record<string, string> = {
  wow: '周环比',
  mom: '月环比',
  yoy: '年同比',
  dod: '日环比',
  pop: '环比上期',
  qoq: '季环比',
}

const SOURCE_LABELS: Record<string, string> = {
  DEFAULT: '默认口径',
  PERSONAL: '个人口径',
  EXPLICIT: '指定口径',
}

const ADDITIVITY_LABELS: Record<string, string> = {
  ADDITIVE: '可加',
  SEMI_ADDITIVE: '半可加',
  NON_ADDITIVE: '不可加',
}

export interface FieldRoleMeta {
  label: string
  tone: 'teal' | 'neutral' | 'policy'
}

const FIELD_ROLES: Record<string, FieldRoleMeta> = {
  METRIC: { label: '指标度量', tone: 'teal' },
  CALIBER_FILTER: { label: '口径过滤', tone: 'teal' },
  TIME: { label: '时间切分', tone: 'neutral' },
  DIMENSION: { label: '分析维度', tone: 'neutral' },
  QUERY_FILTER: { label: '提问过滤', tone: 'neutral' },
  ROW_POLICY: { label: '行级权限', tone: 'policy' },
}

export function compareLabel(key: string): string {
  return COMPARE_LABELS[key.toLowerCase()] ?? key
}

export function caliberSourceLabel(source: string): string {
  return SOURCE_LABELS[source] ?? source
}

export function additivityLabel(additivity: string): string {
  return ADDITIVITY_LABELS[additivity] ?? additivity
}

export function fieldRoleMeta(role: string): FieldRoleMeta {
  return FIELD_ROLES[role] ?? { label: role, tone: 'neutral' }
}

/**
 * Formats a parameterized SQL query for read-only analyst preview by substituting `?`
 * placeholders with quoted parameter literals (ignoring `?` inside single-quoted literals).
 */
export function renderPreviewSql(sql: string, params?: string[]): string {
  if (!params || params.length === 0) return sql
  let out = ''
  let idx = 0
  let inSingle = false
  for (let i = 0; i < sql.length; i++) {
    const ch = sql[i]
    if (ch === "'") {
      out += ch
      if (inSingle && sql[i + 1] === "'") {
        out += "'"
        i++
      } else {
        inSingle = !inSingle
      }
      continue
    }
    if (ch === '?' && !inSingle && idx < params.length) {
      out += formatSqlLiteral(params[idx++] ?? '')
    } else {
      out += ch
    }
  }
  return out
}

function formatSqlLiteral(raw: string): string {
  if (/^-?\d+(?:\.\d+)?$/.test(raw)) return raw
  if (raw === 'true' || raw === 'false' || raw === 'NULL') return raw
  return `'${raw.replace(/'/g, "''")}'`
}

/**
 * Merges lineages across multiple slow-path DAG steps into one deduplicated summary
 * so anomaly-attribution and weekly reports render the same top-level caliber & field table.
 */
export function mergeStepLineages(steps: StepLineage[]): QueryLineage | null {
  if (steps.length === 0) return null
  const calibers = new Set<string>()
  const datasets = new Set<string>()
  const metrics = new Map<string, MetricTrace>()
  const fields = new Map<string, FieldTrace>()
  const rowFilters = new Set<string>()
  const maskedFields = new Set<string>()
  let resolvedTime = steps[0]?.lineage.resolvedTime ?? null
  let unverified = false
  let modelVersion: number | undefined
  let dataAsOf: string | undefined

  for (const s of steps) {
    const l = s.lineage
    if (l.unverified) unverified = true
    if (!resolvedTime && l.resolvedTime) resolvedTime = l.resolvedTime
    if (modelVersion === undefined && l.modelVersion !== undefined) modelVersion = l.modelVersion
    if (!dataAsOf && l.dataAsOf) dataAsOf = l.dataAsOf

    for (const c of l.calibers ?? []) calibers.add(c)
    for (const d of l.datasets ?? []) datasets.add(d)
    for (const m of l.metrics ?? []) {
      const k = `${m.key}@${m.caliberId}`
      if (!metrics.has(k)) metrics.set(k, m)
    }
    for (const f of l.fields ?? []) {
      const k = `${f.role}|${f.dataset}|${f.fieldKey}|${f.table}|${f.column}|${f.rule}`
      if (!fields.has(k)) fields.set(k, f)
    }
    for (const rf of l.rowFilters ?? []) rowFilters.add(rf)
    for (const mf of l.maskedFields ?? []) maskedFields.add(mf)
  }

  return {
    calibers: [...calibers],
    datasets: [...datasets],
    unverified,
    resolvedTime,
    dataAsOf,
    modelVersion,
    metrics: [...metrics.values()],
    fields: [...fields.values()],
    rowFilters: [...rowFilters],
    maskedFields: [...maskedFields],
  }
}
