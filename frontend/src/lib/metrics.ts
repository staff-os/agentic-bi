/** Metric management: the catalog, a metric's detail, caliber changes, review and composites. */

import { formatCell } from './format'
import type { ChartSpec, Column, QueryResult } from './types'

export type AggFunction = 'SUM' | 'COUNT' | 'COUNT_DISTINCT' | 'AVG' | 'MIN' | 'MAX'
export type Additivity = 'ADDITIVE' | 'SEMI_ADDITIVE' | 'NON_ADDITIVE'
export type Polarity = 'HIGHER_BETTER' | 'LOWER_BETTER' | 'NEUTRAL'

export interface Aggregation {
  fn: AggFunction
  field: string
}

export interface FieldFilter {
  field: string
  op: string
  values: unknown[]
}

/** How a caliber computes; exactly one of aggregation, numerator+denominator or expression. */
export interface Definition {
  aggregation?: Aggregation | null
  numerator?: Aggregation | null
  denominator?: Aggregation | null
  filters: FieldFilter[]
  timeField: string
  additivity: Additivity
  expression?: string | null
  /** 从哪个业务日期起适用，只用于提示口径变化；留空时取批准生效当天。 */
  effectiveFrom?: string | null
  nonAdditive?: NonAdditive | null
  conversion?: Conversion | null
}

/** 漏斗转化定义，与聚合、比率和表达式互斥。只能通过接口或语义包配置。 */
export interface Conversion {
  baseMetric: string
  conversionMetric: string
  mode: 'DIMENSION' | 'ENTITY'
  joinDimension?: string | null
  entityRelationId?: string | null
  calc: 'RATE' | 'COUNT'
  windowType: 'WINDOW' | 'OFFSET'
  windowValue: number
  windowUnit: string
}

/** 半累加窗口：各分组取最新或最早快照后再聚合。只能通过接口或语义包配置。 */
export interface NonAdditive {
  dimension: string
  choice: 'MAX' | 'MIN'
  windowGroupings: string[]
}

/** One compared value of a test run or trend. */
export interface Compared {
  label: string
  before: number | null
  after: number | null
  change: number | null
}

export interface Replay {
  weeks: Compared[]
  dimension: string | null
  /** 差值最大的取值，最多 20 个 */
  breakdown: Compared[]
  /** 拆分共读到多少个取值，以及是否被行数上限截断；没有拆分或升级前保存的试算没有这一项 */
  coverage?: { total: number; truncated: boolean } | null
  by: string
  at: string
}

export type ChangeStatus = 'DRAFT' | 'REVIEW' | 'ACTIVE' | 'RETIRED'

export interface CaliberChange {
  caliberId: string
  metric: string
  version: number
  dataset: string
  definition: Definition
  reason: string
  status: ChangeStatus
  proposedBy: string
  proposedAt: string
  submittedAt: string | null
  reviewedBy: string | null
  reviewedAt: string | null
  reviewComment: string | null
  replay: Replay | null
  updatedAt: string
}

export interface MetricEntry {
  offline?: boolean
  key: string
  name: string
  synonyms: string[]
  description: string
  domain: string
  domainName: string
  type: 'atomic' | 'composite'
  unit: string
  format: string
  currentCaliber: string | null
  definition: string
  pending: 'draft' | 'review' | null
  pendingNew: boolean
}

export type VersionStatus = 'current' | 'active' | 'retired' | 'draft' | 'review'

export interface CaliberVersion {
  caliberId: string
  version: number
  status: VersionStatus
  definition: Definition
  text: string
  diff: string[]
  reason: string
  proposedBy: string | null
  proposedAt: string | null
  submittedAt: string | null
  reviewedBy: string | null
  reviewedAt: string | null
  comment: string | null
  replay: Replay | null
  /** 这个版本适用的业务日期，例如「2026-06-01 起」。 */
  applies: string
}

export interface KeyName {
  key: string
  name: string
}

export interface MetricLineage {
  dataset: string
  datasetName: string
  dataSource: string
  table: string
  fields: string[]
  inputs: KeyName[]
}

export interface MetricUse {
  kind: 'dashboard' | 'subscription' | 'alert' | string
  id: string
  title: string
  owner: string
  via: string | null
}

export interface MetricActions {
  edit: boolean
  review: boolean
  rollback: boolean
  note: string | null
}

export interface EditorField {
  key: string
  name: string
  semanticType: 'MEASURE' | 'DIMENSION' | 'TIME' | 'IDENTIFIER' | string
  dataType: string
  values: string[]
}

export interface CaliberEditor {
  fields: EditorField[]
  dimensions: KeyName[]
  metrics: KeyName[]
}

export interface MetricDetail {
  offline?: boolean
  key: string
  name: string
  synonyms: string[]
  description: string
  domainName: string
  type: 'atomic' | 'composite'
  unit: string
  format: string
  owner: string
  current: CaliberVersion | null
  lineage: MetricLineage
  versions: CaliberVersion[]
  uses: MetricUse[]
  composites: KeyName[]
  verifiedQuestions: string[]
  actions: MetricActions
  editor: CaliberEditor | null
}

export interface CaliberReview {
  metric: string
  metricName: string
  caliberId: string
  version: number
  proposedBy: string
  submittedAt: string | null
  reason: string
  diff: string[]
  maxChange: number | null
  newMetric: boolean
}

export interface AtomicDatasetOption {
  key: string
  name: string
  domain: string
  domainName: string
  dataSource: string
  baseTable: string
  defaultTimeField: string
  fields: EditorField[]
  dimensions: KeyName[]
}

export interface NewAtomic {
  key: string
  name: string
  synonyms: string[]
  description: string
  dataset: string
  unit: string
  format: string
  polarity: Polarity
  definition: Definition
  reason: string
}

export interface AtomicForm {
  key: string
  name: string
  synonyms: string
  description: string
  dataset: string
  unit: string
  format: string
  polarity: Polarity
  mode: 'plain' | 'ratio'
  fn: AggFunction
  field: string
  numFn: AggFunction
  numField: string
  denFn: AggFunction
  denField: string
  filters: FilterRow[]
  timeField: string
  additivity: Additivity
  reason: string
}

export interface NewComposite {
  key: string
  name: string
  synonyms: string[]
  description: string
  unit: string
  format: string
  polarity: Polarity
  expression: string
  reason: string
}

export const TYPE_LABEL: Record<string, string> = { atomic: '原子', composite: '复合' }

export const VERSION_LABEL: Record<VersionStatus, string> = {
  current: '当前',
  active: '历史（可用）',
  retired: '已停用',
  draft: '草稿',
  review: '待评审',
}

export const USE_LABEL: Record<string, string> = {
  dashboard: '看板',
  subscription: '订阅',
  alert: '告警',
}

export const AGG_LABEL: Record<AggFunction, string> = {
  SUM: '求和',
  COUNT: '计数',
  COUNT_DISTINCT: '去重计数',
  AVG: '平均',
  MIN: '最小值',
  MAX: '最大值',
}

export const ADDITIVITY_LABEL: Record<Additivity, string> = {
  ADDITIVE: '可加',
  SEMI_ADDITIVE: '半可加（沿时间取期末）',
  NON_ADDITIVE: '不可加',
}

export const OP_LABEL: Record<string, string> = {
  eq: '等于',
  ne: '不等于',
  in: '属于',
  not_in: '不属于',
  gt: '大于',
  gte: '大于等于',
  lt: '小于',
  lte: '小于等于',
  like: '包含',
  is_null: '为空',
}

export const FORMAT_LABEL: Record<string, string> = {
  number: '数值',
  currency: '货币',
  percent: '百分比',
}

export const POLARITY_LABEL: Record<Polarity, string> = {
  HIGHER_BETTER: '越高越好',
  LOWER_BETTER: '越低越好',
  NEUTRAL: '无方向',
}

/** The status column of the catalog. */
export function catalogStatus(m: MetricEntry): string {
  if (m.pendingNew) return '待评审（新指标）'
  if (m.pending === 'review') return '变更待评审'
  if (m.pending === 'draft') return '有草稿'
  return ''
}

/** Catalog rows matching the search text (name, key, synonyms), domain and type. */
export function filterCatalog(
  rows: MetricEntry[],
  text: string,
  domain: string,
  type: string,
): MetricEntry[] {
  const q = text.trim().toLowerCase()
  return rows.filter(
    (m) =>
      (!domain || m.domain === domain) &&
      (!type || m.type === type) &&
      (!q ||
        m.name.toLowerCase().includes(q) ||
        m.key.includes(q) ||
        m.synonyms.some((s) => s.toLowerCase().includes(q))),
  )
}

/** Distinct domains of the catalog, for the filter. */
export function domainsOf(rows: MetricEntry[]): KeyName[] {
  const seen = new Map<string, string>()
  rows.forEach((m) => seen.set(m.domain, m.domainName))
  return [...seen].map(([key, name]) => ({ key, name }))
}

/** {@code gmv@v2} as {@code v2}. */
export function versionOf(caliberId: string | null): string {
  if (!caliberId) return '—'
  const at = caliberId.lastIndexOf('@')
  return at < 0 ? caliberId : caliberId.slice(at + 1)
}

/** A change as a signed percentage, e.g. -0.69%. */
export function percent(change: number | null): string {
  if (change === null) return '—'
  const p = change * 100
  return `${p > 0 ? '+' : ''}${p.toFixed(2)}%`
}

/** A week start as {@code 12-07 周}; other labels unchanged. */
export function weekLabel(label: string): string {
  return /^\d{4}-\d{2}-\d{2}$/.test(label) ? `${label.slice(5)} 周` : label
}

/** A metric value for the comparison tables. */
export function value(v: number | null, format: string, unit: string): string {
  const column: Column = { name: 'v', role: 'metric', label: '', format, unit }
  return formatCell(v, column)
}

/** One line on a test run: the average and largest weekly change. */
export function replaySummary(r: Replay): string {
  const changes = r.weeks.map((w) => w.change).filter((c): c is number => c !== null)
  if (changes.length === 0) {
    return r.weeks.some((w) => w.before === null)
      ? '新指标，没有可对比的旧口径'
      : '没有可对比的数据'
  }
  const avg = changes.reduce((a, b) => a + b, 0) / changes.length
  let largest = r.weeks[0] as Compared
  for (const w of r.weeks) {
    if (w.change !== null && Math.abs(w.change) > Math.abs(largest.change ?? 0)) largest = w
  }
  return `近 ${r.weeks.length} 周平均 ${percent(avg)}，最大 ${percent(largest.change)}（${weekLabel(largest.label)}）`
}

/** 升级前保存的试算，每个口径最多取这么多个取值。 */
const PREVIEW_ROWS = 20

/** 按维度拆分的对比没有列全，或有取值名称相同时的说明，都没有时为空。 */
export function splitNote(r: Replay): string | null {
  if (!r.dimension) return null
  const notes = [coverageNote(r), sameNameNote(r)].filter(Boolean)
  return notes.length ? notes.join('') : null
}

function coverageNote(r: Replay): string | null {
  const shown = r.breakdown.length
  if (!r.coverage) {
    // 升级前脱敏后名称相同的取值只保留了一个，留下的数值不可靠。
    const masked = r.breakdown.some((x) => x.label.includes('*'))
    return masked || shown >= PREVIEW_ROWS
      ? `这次试算保存于升级前，每个口径最多取了 ${PREVIEW_ROWS} 个取值，脱敏后同名的只保留一个，对比可能有遗漏或错位。仍在评审的，请由提交人撤回后重新试算并提交。`
      : null
  }
  const { total, truncated } = r.coverage
  const order = r.weeks.every((w) => w.before === null) ? '按数值' : '按新旧差值'
  if (truncated) {
    return `取值过多，超过查询行数上限，只读到 ${total} 个，对比不完整。${order}从大到小列出 ${shown} 个。`
  }
  return total > shown
    ? `共 ${total} 个取值，${order}从大到小列出 ${shown} 个，省略 ${total - shown} 个。`
    : null
}

function sameNameNote(r: Replay): string | null {
  const names = new Set(r.breakdown.map((x) => x.label))
  return names.size < r.breakdown.length
    ? '部分取值脱敏后名称相同，每一行仍是一个单独的取值。'
    : null
}

/** The version a rollback goes back to: the latest earlier version still usable. */
export function rollbackTarget(d: MetricDetail): CaliberVersion | null {
  const current = d.current
  if (!current) return null
  const earlier = d.versions.filter((v) => v.status === 'active' && v.version < current.version)
  return earlier.length ? (earlier[earlier.length - 1] as CaliberVersion) : null
}

/** The open draft or version under review, if any. */
export function openVersion(d: MetricDetail): CaliberVersion | null {
  return d.versions.find((v) => v.status === 'draft' || v.status === 'review') ?? null
}

/** A metric's trend as a result the chart component draws. */
export function trendResult(
  rows: Compared[],
  d: Pick<MetricDetail, 'name' | 'unit' | 'format'>,
): {
  spec: ChartSpec
  result: QueryResult
} {
  return {
    spec: { type: 'line', x: 'week', y: ['value'], series: null, percent: false },
    result: {
      status: 'ok',
      columns: [
        { name: 'week', role: 'time', label: '周' },
        { name: 'value', role: 'metric', label: d.name, unit: d.unit, format: d.format },
      ],
      rows: rows.map((r) => ({ week: weekLabel(r.label), value: r.after })),
      rowCount: rows.length,
      truncated: false,
      resultId: '',
      warnings: [],
      lineage: { calibers: [], datasets: [], unverified: false },
    },
  }
}

// ---------------------------------------------------------------- the caliber editor

/** A filter as edited: values as one comma-separated text. */
export interface FilterRow {
  field: string
  op: string
  values: string
}

/** The caliber editor's form. */
export interface CaliberForm {
  mode: 'plain' | 'ratio' | 'expression' | 'conversion'
  fn: AggFunction
  field: string
  numFn: AggFunction
  numField: string
  denFn: AggFunction
  denField: string
  filters: FilterRow[]
  timeField: string
  additivity: Additivity
  expression: string
  /** 口径生效日期（yyyy-MM-dd），空字符串表示未填写。 */
  effectiveFrom: string
  /** 表单不提供修改，保存时原样带回。 */
  nonAdditive?: NonAdditive
  /** 表单不提供修改，保存时原样带回。 */
  conversion?: Conversion
  reason: string
}

const NUMERIC = /^(int|integer|bigint|smallint|tinyint|decimal|numeric|double|float|real)/i

/** The form for a definition. */
export function toForm(d: Definition, reason = ''): CaliberForm {
  const agg = d.aggregation
  const num = d.numerator
  const den = d.denominator
  return {
    mode: d.expression ? 'expression' : d.conversion ? 'conversion' : num ? 'ratio' : 'plain',
    fn: agg?.fn ?? 'SUM',
    field: agg?.field ?? '',
    numFn: num?.fn ?? 'SUM',
    numField: num?.field ?? '',
    denFn: den?.fn ?? 'SUM',
    denField: den?.field ?? '',
    filters: d.filters.map((f) => ({ field: f.field, op: f.op, values: f.values.join(', ') })),
    timeField: d.timeField,
    additivity: d.additivity,
    expression: d.expression ?? '',
    effectiveFrom: d.effectiveFrom ?? '',
    ...(d.nonAdditive && { nonAdditive: d.nonAdditive }),
    ...(d.conversion && { conversion: d.conversion }),
    reason,
  }
}

/** The definition the form describes; values of numeric fields are sent as numbers. */
export function fromForm(f: CaliberForm, fields: EditorField[]): Definition {
  if (f.mode === 'expression') {
    return {
      filters: [],
      timeField: '',
      additivity: 'NON_ADDITIVE',
      expression: f.expression.trim(),
      effectiveFrom: f.effectiveFrom || null,
    }
  }
  const numeric = (field: string) =>
    NUMERIC.test(fields.find((x) => x.key === field)?.dataType ?? '')
  return {
    aggregation: f.mode === 'plain' ? { fn: f.fn, field: f.field } : null,
    numerator: f.mode === 'ratio' ? { fn: f.numFn, field: f.numField } : null,
    denominator: f.mode === 'ratio' ? { fn: f.denFn, field: f.denField } : null,
    filters: f.filters
      .filter((r) => r.field)
      .map((r) => ({
        field: r.field,
        op: r.op,
        values:
          r.op === 'is_null'
            ? []
            : r.values
                .split(/[,，、]/)
                .map((v) => v.trim())
                .filter((v) => v !== '')
                .map((v) => (numeric(r.field) && !Number.isNaN(Number(v)) ? Number(v) : v)),
      })),
    timeField: f.timeField,
    additivity: f.additivity,
    expression: null,
    effectiveFrom: f.effectiveFrom || null,
    ...(f.nonAdditive && { nonAdditive: f.nonAdditive }),
    ...(f.conversion && { conversion: f.conversion }),
  }
}

/** What stops the form being saved, or null. */
export function formProblem(f: CaliberForm): string | null {
  if (!f.reason.trim()) return '请填写变更原因'
  if (f.reason.trim().length > 500) return '变更原因最多 500 字'
  if (f.mode === 'expression') return f.expression.trim() ? null : '请填写表达式'
  if (f.mode === 'conversion') return null
  if (f.mode === 'plain' && !f.field) return '请选择聚合字段'
  if (f.mode === 'ratio' && (!f.numField || !f.denField)) return '请选择分子和分母字段'
  if (!f.timeField) return '请选择时间字段'
  return null
}

/** The expression with a metric key added at the end. */
export function insertMetric(expression: string, key: string): string {
  const e = expression.trimEnd()
  if (!e) return key
  return /[+\-*/(]$/.test(e) ? `${e} ${key}` : `${e} / ${key}`
}

/** A new composite metric's form, blank. */
export function blankComposite(): NewComposite {
  return {
    key: '',
    name: '',
    synonyms: [],
    description: '',
    unit: '',
    format: 'number',
    polarity: 'HIGHER_BETTER',
    expression: '',
    reason: '',
  }
}

/** A new atomic metric's form, initialized from the chosen dataset when available. */
export function blankAtomic(dataset?: AtomicDatasetOption): AtomicForm {
  return {
    key: '',
    name: '',
    synonyms: '',
    description: '',
    dataset: dataset?.key ?? '',
    unit: '',
    format: 'number',
    polarity: 'HIGHER_BETTER',
    mode: 'plain',
    fn: 'SUM',
    field: '',
    numFn: 'SUM',
    numField: '',
    denFn: 'SUM',
    denField: '',
    filters: [],
    timeField: dataset?.defaultTimeField ?? '',
    additivity: 'ADDITIVE',
    reason: '',
  }
}

/** Widest additivity allowed for the atomic calculation mode/function. */
export function inferAtomicAdditivity(form: Pick<AtomicForm, 'mode' | 'fn'>): Additivity {
  if (form.mode === 'ratio') return 'NON_ADDITIVE'
  if (form.fn === 'SUM' || form.fn === 'COUNT') return 'ADDITIVE'
  if (form.fn === 'MIN' || form.fn === 'MAX') return 'SEMI_ADDITIVE'
  return 'NON_ADDITIVE'
}

/** Converts an atomic metric form into the API request payload. */
export function toNewAtomic(form: AtomicForm, fields: EditorField[]): NewAtomic {
  const caliber: CaliberForm = {
    mode: form.mode,
    fn: form.fn,
    field: form.field,
    numFn: form.numFn,
    numField: form.numField,
    denFn: form.denFn,
    denField: form.denField,
    filters: form.filters,
    timeField: form.timeField,
    additivity: form.additivity,
    expression: '',
    effectiveFrom: '',
    reason: form.reason,
  }
  return {
    key: form.key.trim(),
    name: form.name.trim(),
    synonyms: form.synonyms
      .split(/[,，、]/)
      .map((s) => s.trim())
      .filter(Boolean),
    description: form.description.trim(),
    dataset: form.dataset,
    unit: form.unit.trim(),
    format: form.format,
    polarity: form.polarity,
    definition: fromForm(caliber, fields),
    reason: form.reason.trim(),
  }
}

/** What stops an atomic metric being previewed or submitted, or null. */
export function atomicProblem(a: AtomicForm, submitting: boolean): string | null {
  if (!a.dataset) return '请选择来源数据集'
  if (!a.name.trim()) return '请填写名称'
  if (!/^[a-z][a-z0-9_]{1,62}$/.test(a.key.trim())) {
    return '标识只能用小写字母开头，包含小写字母、数字和下划线，2–63 个字符'
  }
  if (a.mode === 'plain' && !a.field) return '请选择统计字段'
  if (a.mode === 'ratio' && (!a.numField || !a.denField)) return '请选择分子和分母字段'
  if (!a.timeField) return '请选择时间字段'
  if (submitting && !a.reason.trim()) return '请填写新建原因'
  if (a.reason.trim().length > 500) return '新建原因最多 500 字'
  return null
}

/** What stops a composite metric being tried or submitted, or null. */
export function compositeProblem(c: NewComposite, submitting: boolean): string | null {
  if (!c.name.trim()) return '请填写名称'
  if (!/^[a-z][a-z0-9_]{1,62}$/.test(c.key.trim())) {
    return '标识只能用小写字母开头，包含小写字母、数字和下划线，2–63 个字符'
  }
  if (!c.expression.trim()) return '请填写表达式'
  if (submitting && !c.reason.trim()) return '请填写新建原因'
  return null
}

export type MetricPolicy = { stages: string[][]; effectiveAt?: string }
export type ReviewProgress = {
  policy: MetricPolicy
  votes: { reviewer: string; at: string; comment?: string }[]
  waiting: string[]
  ready: boolean
  canVote: boolean
}
export type Steward = { id: string; name: string }
