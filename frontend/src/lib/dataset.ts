/** Dataset modeling: types mirroring /api/v1/datasets and pure helpers for the editor. */

export type Role = 'TIME' | 'DIMENSION' | 'MEASURE' | 'IDENTIFIER'
export type JoinType = 'LEFT' | 'INNER'
export type Cardinality = 'MANY_TO_ONE' | 'ONE_TO_ONE' | 'ONE_TO_MANY'
export type AggFunction = 'SUM' | 'COUNT' | 'COUNT_DISTINCT' | 'AVG' | 'MIN' | 'MAX'
export type Additivity = 'ADDITIVE' | 'SEMI_ADDITIVE' | 'NON_ADDITIVE'
export type Polarity = 'HIGHER_BETTER' | 'LOWER_BETTER' | 'NEUTRAL'
export type DatasetStatus = 'DRAFT' | 'PUBLISHED' | 'CHANGED' | 'FAILED' | 'CODE'

export interface TableRef {
  table: string
  alias: string
  sql?: string | null
}

/** Whether a dataset base is backed by custom SQL rather than a physical table. */
export function isSqlBase(base: TableRef): boolean {
  return Boolean(base.sql && base.sql.trim().length > 0)
}

export interface SqlCheckColumn {
  name: string
  dataType: string
  role: Role | string
  suggestedName: string
}

export interface SqlCheckResult {
  columns: SqlCheckColumn[]
  rows: unknown[][]
  referencedTables: string[]
}

export interface KeyPair {
  baseColumn: string
  lookupColumn: string
}

export interface JoinSpec {
  evidence?: string | null
  table: string
  alias: string
  type: JoinType
  cardinality: Cardinality
  keys: KeyPair[]
  /** 维表默认过滤条件，编译期下推至 JOIN 前单表子查询。 */
  filters?: FilterSpec[]
  /** 受控 2 级雪花维表的上级关联表别名；为空表示直接关联主表。 */
  parentAlias?: string | null
}

export interface FieldSpec {
  key: string
  alias: string
  column: string
  dataType: string
  role: Role
  name: string
  description: string
  sensitivity: number
  hidden: boolean
  dimension: string | null
  suspectedSensitive: boolean
  /** How a calculated or group field is computed; absent for a column. */
  calc?: Calc | null
}

/** A named group of values of a group field. */
export interface CalcGroup {
  name: string
  values: string[]
}

/** How a calculated field is computed: an expression, or groups of another field's values. */
export interface Calc {
  kind: 'expression' | 'group'
  expression: string | null
  source: string | null
  mode: 'values' | 'ranges' | null
  groups: CalcGroup[]
  breaks: number[]
  other: string | null
}

export interface ValueSpec {
  value: string
  aliases: string[]
  /** What a stored code stands for; answers show it instead of the code. */
  label?: string
}

export interface DimensionSpec {
  key: string
  name: string
  synonyms: string[]
  type: 'NORMAL' | 'TIME' | 'GEO' | 'HIERARCHY'
  parent: string | null
  values: ValueSpec[]
}

export interface AggSpec {
  function: AggFunction
  field: string
}

export interface FilterSpec {
  field: string
  op: string
  values: string[]
}

export interface MetricSpec {
  key: string
  fileEvidence?: string | null
  name: string
  synonyms: string[]
  description: string
  aggregation: AggSpec | null
  numerator: AggSpec | null
  denominator: AggSpec | null
  filters: FilterSpec[]
  additivity: Additivity
  unit: string
  format: string
  polarity: Polarity
}

/** 按日期切换底表的一段：起止日期都含当天，留空表示不限。 */
export interface TableSegment {
  targetTable: string
  effectiveFrom: string | null
  effectiveTo: string | null
  label: string | null
}

export interface DatasetSpec {
  key: string
  name: string
  description: string
  domain: string
  dataSource: string
  grain: string
  freshnessSla: string
  base: TableRef
  joins: JoinSpec[]
  timeField: string | null
  fields: FieldSpec[]
  dimensions: DimensionSpec[]
  metrics: MetricSpec[]
  /** 按日期切换的底表，从早到晚；空数组表示只读取主表。 */
  segments?: TableSegment[]
  /** 主表默认过滤条件（全局继承），编译期下推至 JOIN 前单表子查询。 */
  baseFilters?: FilterSpec[]
}

export interface DatasetSummary {
  key: string
  name: string
  domain: string
  dataSource: string
  baseTable: string
  status: DatasetStatus
  fields: number
  metrics: number
  updatedBy: string
  updatedAt: string | null
}

export interface DatasetView {
  draft: DatasetSpec
  status: DatasetStatus
  readOnly: boolean
  version: number
  publishedVersion: number
  publishedAt: string | null
  publishedBy: string | null
  lastError: string | null
  publishedMetrics: string[]
  rowPolicies: Record<string, string>
}

export interface Options {
  domains: { key: string; name: string }[]
  dataSources: { key: string; name: string; type: string; builtIn: boolean }[]
  dimensions: {
    key: string
    name: string
    synonyms: string[]
    rowPolicyAttribute: string | null
  }[]
  metrics: string[]
}

export interface CreateRequest {
  key: string
  name: string
  description: string
  domain: string
  dataSource: string
  table: string
  sql?: string | null
}

export interface JoinSuggestion {
  join: JoinSpec
  fields: FieldSpec[]
  dimensions: DimensionSpec[]
  skipped: string[]
}

export interface JoinCheck {
  completed: boolean
  lookupUnique: boolean
  duplicates: string[]
  sampledRows: number
  matchedRows: number
  matchRate: number
  error: string | null
}

export interface CollectedValues {
  values: { value: string; rows: number }[]
  truncated: boolean
}

export interface Issue {
  level: 'error' | 'warning'
  target: string
  message: string
}

export interface Validation {
  publishable: boolean
  issues: Issue[]
  joinChecks: Record<string, JoinCheck>
  changes: string[]
  questions: string[]
  relationAudits?: RelationAudit[]
}

export interface RelationAudit {
  alias: string
  status: 'PASSED' | 'FAILED' | 'UNKNOWN'
  reason: string
  beforeRows: number
  afterRows: number
  beforeIdentities?: number | null
  afterIdentities?: number | null
  unmatchedRows: number
  multipleRows: number
  nullRows: number
  duplicateGroups: number
  totals: { metric: string; before?: string | null; after?: string | null }[]
}

export interface PublishResult {
  dataset: DatasetView
  modelVersion: number
  validation: Validation
}

export const STATUS_LABEL: Record<DatasetStatus, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  CHANGED: '已发布 · 有未发布修改',
  FAILED: '发布失败',
  CODE: '代码管理',
}

export const ROLE_LABEL: Record<Role, string> = {
  TIME: '时间',
  DIMENSION: '维度',
  MEASURE: '度量',
  IDENTIFIER: '标识',
}

export const ROLE_ORDER: Role[] = ['TIME', 'DIMENSION', 'MEASURE', 'IDENTIFIER']

export const SENSITIVITY_LABEL = ['公开', '内部', '敏感', '机密']

export const AGG_LABEL: Record<AggFunction, string> = {
  SUM: '求和',
  COUNT: '计数',
  COUNT_DISTINCT: '去重计数',
  AVG: '平均',
  MIN: '最小',
  MAX: '最大',
}

export const ADDITIVITY_LABEL: Record<Additivity, string> = {
  ADDITIVE: '可加（各维度可直接相加）',
  SEMI_ADDITIVE: '期末值（时间上取最后一天，如库存）',
  NON_ADDITIVE: '不可加（按分组重新计算，如比率、去重数）',
}

export const FORMAT_LABEL: Record<string, string> = {
  number: '数字',
  percent: '百分比',
  currency: '金额',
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
  between: '介于',
  like: '匹配',
  is_null: '为空',
}

const ACTION_LABEL: Record<string, string> = {
  'dataset.create': '创建',
  'dataset.save': '保存草稿',
  'dataset.publish': '发布',
  'dataset.relation-audit': '复验已发布关联',
  'dataset.delete': '删除',
  'dataset.discover': '分析建模建议',
  'dataset.adopt': '核验建模建议',
  'dataset.check-join': '关联检查',
  'dataset.collect-values': '采集取值',
  'dataset.preview': '预览数据',
  'dataset.trial': '试算指标',
}

export function actionLabel(action: string): string {
  return ACTION_LABEL[action] ?? action
}

/** Splits "a, b，c、d" into trimmed, non-empty, distinct parts. */
export function parseList(text: string): string[] {
  const out: string[] = []
  for (const part of text.split(/[,，、\n]/)) {
    const v = part.trim()
    if (v && !out.includes(v)) out.push(v)
  }
  return out
}

/** 更换运算符。「为空」不带取值，残留的取值在页面上看不见，却会让发布校验失败。 */
export function withOperator(filter: FilterSpec, op: string): FilterSpec {
  return { ...filter, op, values: op === 'is_null' ? [] : filter.values }
}

/** A key based on `base` that is not in `taken`. */
export function uniqueKey(base: string, taken: Iterable<string>): string {
  const used = new Set(taken)
  const clean =
    base
      .toLowerCase()
      .replace(/[^a-z0-9_]/g, '_')
      .replace(/^[^a-z]+/, '')
      .slice(0, 40) || 'item'
  let key = clean
  for (let n = 2; used.has(key); n++) key = `${clean}_${n}`
  return key
}

/** Fields grouped by role in display order; groups without fields are left out. */
export function groupFields(fields: FieldSpec[]): [Role, FieldSpec[]][] {
  return ROLE_ORDER.map(
    (r) => [r, fields.filter((f) => f.role === r)] as [Role, FieldSpec[]],
  ).filter(([, list]) => list.length > 0)
}

/** Issues about one target, errors first. */
export function issuesFor(issues: Issue[], target: string): Issue[] {
  return issues
    .filter((i) => i.target === target)
    .sort((a, b) => (a.level === b.level ? 0 : a.level === 'error' ? -1 : 1))
}

/** The editor tab an issue belongs to. */
export function tabOf(issue: Issue): 'model' | 'fields' | 'metrics' | 'freshness' {
  if (issue.target.startsWith('join:') || issue.target === 'segments') return 'model'
  if (issue.target.startsWith('metric:')) return 'metrics'
  if (issue.target === 'freshness') return 'freshness'
  return 'fields'
}

export function updateField(d: DatasetSpec, key: string, patch: Partial<FieldSpec>): DatasetSpec {
  return { ...d, fields: d.fields.map((f) => (f.key === key ? { ...f, ...patch } : f)) }
}

/** Dimensions the dataset creates that no field binds any more are dropped. */
export function pruneDimensions(d: DatasetSpec): DatasetSpec {
  const bound = new Set(d.fields.map((f) => f.dimension).filter(Boolean))
  return { ...d, dimensions: d.dimensions.filter((x) => bound.has(x.key)) }
}

/**
 * Changes a field's role. A field that becomes a dimension gets a new dimension of its own (it can
 * be switched to a shared one afterwards); one that stops being a dimension loses its binding.
 */
export function setRole(
  d: DatasetSpec,
  key: string,
  role: Role,
  existingDimensions: string[],
): DatasetSpec {
  const field = d.fields.find((f) => f.key === key)
  if (!field || field.role === role) return d
  let next = d
  if (role === 'DIMENSION') {
    const dimKey = uniqueKey(field.key, [...existingDimensions, ...d.dimensions.map((x) => x.key)])
    next = {
      ...d,
      dimensions: [
        ...d.dimensions,
        { key: dimKey, name: field.name, synonyms: [], type: 'NORMAL', parent: null, values: [] },
      ],
    }
    next = updateField(next, key, { role, dimension: dimKey })
  } else {
    next = updateField(d, key, { role, dimension: null })
  }
  if (d.timeField === key && role !== 'TIME') next = { ...next, timeField: null }
  return pruneDimensions(next)
}

/** Binds a field to a shared dimension, or (key === null) to a new one of its own. */
export function bindDimension(
  d: DatasetSpec,
  fieldKey: string,
  dimension: string | null,
  existingDimensions: string[],
): DatasetSpec {
  const field = d.fields.find((f) => f.key === fieldKey)
  if (!field) return d
  if (dimension !== null) return pruneDimensions(updateField(d, fieldKey, { dimension }))
  const dimKey = uniqueKey(field.key, [...existingDimensions, ...d.dimensions.map((x) => x.key)])
  const next: DatasetSpec = {
    ...d,
    dimensions: [
      ...d.dimensions,
      { key: dimKey, name: field.name, synonyms: [], type: 'NORMAL', parent: null, values: [] },
    ],
  }
  return pruneDimensions(updateField(next, fieldKey, { dimension: dimKey }))
}

export function updateDimension(
  d: DatasetSpec,
  key: string,
  patch: Partial<DimensionSpec>,
): DatasetSpec {
  return { ...d, dimensions: d.dimensions.map((x) => (x.key === key ? { ...x, ...patch } : x)) }
}

/** Adds a suggested lookup join with its fields and dimensions. */
export function addJoin(d: DatasetSpec, s: JoinSuggestion, join: JoinSpec): DatasetSpec {
  return {
    ...d,
    joins: [...d.joins, join],
    fields: [...d.fields, ...s.fields],
    dimensions: [...d.dimensions, ...s.dimensions],
  }
}

/** Removes a join, the fields on its table and dimensions only they used. */
export function removeJoin(d: DatasetSpec, alias: string): DatasetSpec {
  const fields = d.fields.filter((f) => f.alias !== alias)
  const timeField = fields.some((f) => f.key === d.timeField) ? d.timeField : null
  return pruneDimensions({
    ...d,
    joins: d.joins.filter((j) => j.alias !== alias),
    fields,
    timeField,
  })
}

export function replaceJoin(d: DatasetSpec, join: JoinSpec): DatasetSpec {
  return { ...d, joins: d.joins.map((j) => (j.alias === join.alias ? join : j)) }
}

/** Adds a metric, or replaces the one with key `original`. */
export function upsertMetric(d: DatasetSpec, m: MetricSpec, original: string | null): DatasetSpec {
  if (original === null) return { ...d, metrics: [...d.metrics, m] }
  return { ...d, metrics: d.metrics.map((x) => (x.key === original ? m : x)) }
}

export function removeMetric(d: DatasetSpec, key: string): DatasetSpec {
  return { ...d, metrics: d.metrics.filter((m) => m.key !== key) }
}

/** The roll-up rule that follows from how a metric is computed. */
export function inferAdditivity(m: Pick<MetricSpec, 'aggregation' | 'numerator'>): Additivity {
  if (m.numerator) return 'NON_ADDITIVE'
  const fn = m.aggregation?.function
  return fn === 'SUM' || fn === 'COUNT' ? 'ADDITIVE' : 'NON_ADDITIVE'
}

export function emptyMetric(): MetricSpec {
  return {
    key: '',
    name: '',
    synonyms: [],
    description: '',
    aggregation: { function: 'SUM', field: '' },
    numerator: null,
    denominator: null,
    filters: [],
    additivity: 'ADDITIVE',
    unit: '',
    format: 'number',
    polarity: 'HIGHER_BETTER',
  }
}

function aggText(a: AggSpec | null, fields: FieldSpec[]): string {
  if (!a) return '?'
  const f = fields.find((x) => x.key === a.field)
  return `${a.function}(${f ? f.name : a.field || '?'})`
}

/** How a metric is computed, e.g. "SUM(浏览量)" or "SUM(跳出访客数) / SUM(访客数)". */
export function formula(m: MetricSpec, fields: FieldSpec[]): string {
  const base = m.numerator
    ? `${aggText(m.numerator, fields)} / ${aggText(m.denominator, fields)}`
    : aggText(m.aggregation, fields)
  if (m.filters.length === 0) return base
  const conds = m.filters.map((f) => {
    const field = fields.find((x) => x.key === f.field)
    return `${field ? field.name : f.field} ${OP_LABEL[f.op] ?? f.op} ${f.values.join('、')}`.trim()
  })
  return `${base}，条件：${conds.join(' 且 ')}`
}

export type MetricErrors = Partial<
  Record<'key' | 'name' | 'aggregation' | 'ratio' | 'filters', string>
>

const KEY = /^[a-z][a-z0-9_]{0,62}$/
const ARITY: Record<string, [number, number]> = {
  eq: [1, 1],
  ne: [1, 1],
  gt: [1, 1],
  gte: [1, 1],
  lt: [1, 1],
  lte: [1, 1],
  like: [1, 1],
  between: [2, 2],
  in: [1, 1000],
  not_in: [1, 1000],
  is_null: [0, 0],
}

/** Checks the metric form before it goes into the draft; the server checks again on publish. */
export function validateMetric(
  m: MetricSpec,
  d: DatasetSpec,
  takenKeys: string[],
  original: string | null,
): MetricErrors {
  const e: MetricErrors = {}
  if (!KEY.test(m.key)) e.key = '标识只能使用小写字母、数字和下划线，以字母开头'
  else if (
    m.key !== original &&
    (takenKeys.includes(m.key) || d.metrics.some((x) => x.key === m.key))
  )
    e.key = `标识 ${m.key} 已被使用`
  if (!m.name.trim()) e.name = '请填写指标名称'
  const measure = (a: AggSpec | null) => {
    if (!a || !a.field) return '请选择字段'
    const f = d.fields.find((x) => x.key === a.field)
    if (!f) return `字段 ${a.field} 不存在`
    if (['SUM', 'AVG', 'MIN', 'MAX'].includes(a.function) && f.role !== 'MEASURE')
      return `${AGG_LABEL[a.function]}只能用于度量字段`
    return null
  }
  if (m.numerator || m.denominator) {
    const err = measure(m.numerator) ?? measure(m.denominator)
    if (err) e.ratio = err
  } else {
    const err = measure(m.aggregation)
    if (err) e.aggregation = err
  }
  for (const f of m.filters) {
    const arity = ARITY[f.op]
    if (!f.field || !d.fields.some((x) => x.key === f.field)) e.filters = '请为每个条件选择字段'
    else if (!arity) e.filters = `不支持的运算符 ${f.op}`
    else if (f.values.length < arity[0] || f.values.length > arity[1])
      e.filters = `条件「${OP_LABEL[f.op]}」的取值个数不对`
  }
  return e
}

export function matchRateText(c: JoinCheck): string {
  if (!c.completed) return `未完成检查：${c.error ?? '未知原因'}`
  if (!c.lookupUnique && !c.duplicates.length) return '目标键不唯一'
  if (!c.sampledRows) return '无主表样本，无法判断匹配率'
  const parts = [c.lookupUnique ? '键唯一' : `键不唯一（如 ${c.duplicates.join('、')}）`]
  parts.push(
    `匹配率 ${(c.matchRate * 100).toFixed(1)}%（抽样 ${c.sampledRows.toLocaleString('zh-CN')} 行）`,
  )
  return parts.join(' · ')
}

export const JOIN_TYPE_LABEL: Record<JoinType, string> = {
  LEFT: '左关联',
  INNER: '内关联',
}

export const CARDINALITY_LABEL: Record<Cardinality, string> = {
  MANY_TO_ONE: '多对一',
  ONE_TO_ONE: '一对一',
  ONE_TO_MANY: '一对多',
}

/** True when two drafts differ (what the editor uses for "unsaved changes"). */
export function changed(a: DatasetSpec, b: DatasetSpec): boolean {
  return JSON.stringify(a) !== JSON.stringify(b)
}

// ---------------------------------------------------------------- 按日期切换底表

/** 与后端 SegmentChecks.MAX_SEGMENTS 一致。 */
export const MAX_SEGMENTS = 20

/** {@code day} 前后若干天的日期，按日历计算，不受时区影响。 */
export function shiftDay(day: string, days: number): string {
  const d = new Date(`${day}T00:00:00Z`)
  if (Number.isNaN(d.getTime())) return day
  d.setUTCDate(d.getUTCDate() + days)
  return d.toISOString().slice(0, 10)
}

/** 开始分段时的两行：旧表待选择，主表作为当前这一段。 */
export function startSegments(d: DatasetSpec): DatasetSpec {
  const blank = { effectiveFrom: null, effectiveTo: null, label: null }
  return {
    ...d,
    segments: [
      { ...blank, targetTable: '' },
      { ...blank, targetTable: d.base.table },
    ],
  }
}

/** 在最后追加一段，从上一段的次日开始。 */
export function addSegment(d: DatasetSpec): DatasetSpec {
  const list = d.segments ?? []
  const end = list.at(-1)?.effectiveTo ?? null
  return {
    ...d,
    segments: [
      ...list,
      {
        targetTable: '',
        effectiveFrom: end && shiftDay(end, 1),
        effectiveTo: null,
        label: null,
      },
    ],
  }
}

/** 少于两段就不再切换，恢复为只读取主表。 */
export function removeSegment(d: DatasetSpec, index: number): DatasetSpec {
  const list = (d.segments ?? []).filter((_, i) => i !== index)
  return { ...d, segments: list.length < 2 ? [] : list }
}

/**
 * 修改一段。改起止日期时，相邻一段的日期若为空或原本与它相接，就一起调整，保持首尾相接；已经另外填写的日期不动。
 */
export function updateSegment(
  d: DatasetSpec,
  index: number,
  patch: Partial<TableSegment>,
): DatasetSpec {
  const list = [...(d.segments ?? [])]
  const old = list[index]
  if (!old) return d
  list[index] = { ...old, ...patch }
  const before = list[index - 1]
  const from = patch.effectiveFrom
  if (before && from) {
    const linked = old.effectiveFrom && before.effectiveTo === shiftDay(old.effectiveFrom, -1)
    if (!before.effectiveTo || linked) {
      list[index - 1] = { ...before, effectiveTo: shiftDay(from, -1) }
    }
  }
  const after = list[index + 1]
  const to = patch.effectiveTo
  if (after && to) {
    const linked = old.effectiveTo && after.effectiveFrom === shiftDay(old.effectiveTo, 1)
    if (!after.effectiveFrom || linked) {
      list[index + 1] = { ...after, effectiveFrom: shiftDay(to, 1) }
    }
  }
  return { ...d, segments: list }
}

/** 编辑时即可发现的分段问题；列和类型由服务端检查。 */
export function segmentProblems(d: DatasetSpec): string[] {
  const list = d.segments ?? []
  if (list.length === 0) return []
  if (list.some((s) => !s.targetTable)) return ['请为每一段选择底表']
  const out: string[] = []
  if (!list.some((s) => s.targetTable.toLowerCase() === d.base.table.toLowerCase())) {
    out.push(`主表 ${d.base.table} 须是其中一段`)
  }
  if (list.some((s) => s.effectiveFrom && s.effectiveTo && s.effectiveFrom > s.effectiveTo)) {
    return [...out, '结束日期不能早于起始日期']
  }
  const sorted = [...list].sort((a, b) =>
    (a.effectiveFrom ?? '').localeCompare(b.effectiveFrom ?? ''),
  )
  sorted.slice(1).forEach((next, i) => {
    const prev = sorted[i] as TableSegment
    if (!prev.effectiveTo || !next.effectiveFrom || next.effectiveFrom <= prev.effectiveTo) {
      out.push(`${prev.targetTable} 与 ${next.targetTable} 的日期重叠，请填写切换日`)
    } else if (next.effectiveFrom > shiftDay(prev.effectiveTo, 1)) {
      const first = shiftDay(prev.effectiveTo, 1)
      const last = shiftDay(next.effectiveFrom, -1)
      out.push(`${first === last ? first : `${first} 至 ${last}`} 没有对应的底表`)
    }
  })
  return out
}
