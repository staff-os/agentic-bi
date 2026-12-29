import type { Calculation, Summary } from './analysis'
import { lineFields, rankField, withCalculations } from './calculationCharts'
import { DAY_LABEL } from './holidays'
import type { ChartSpec, Column, QueryResult, ResolvedTimePeriod } from './types'

/** A time range of the query protocol: relative (with n for last_n_*) or start/end dates. */
export interface TimeRange {
  relative?: string
  n?: number
  start?: string
  end?: string
  last_year?: { start: string; end: string }
}

export interface FilterLeaf {
  field: string
  op: string
  value: unknown
}

export interface FilterNode {
  and?: FilterNode[]
  or?: FilterNode[]
  field?: string
  op?: string
  value?: unknown
}

/** A semantic query (semq/v1) as the API returns it. */
export interface SemanticQuery {
  version: string
  dataset?: string
  metrics: {
    metric: string
    caliber?: string
    alias?: string
    projection?: {
      operation: 'average' | 'subset' | 'row_cost' | 'weighted_price'
      field: string
      value?: string
    }
  }[]
  dimensions: { dimension: string; level?: string; alias?: string }[]
  derived?: { name: string; expr?: string }[]
  filters?: FilterNode
  having?: FilterNode
  time?: {
    field?: string
    timezone?: string
    calendar?: string
    grain?: string
    range?: TimeRange
    compare?: string[]
    /** 只看工作日、休息日或法定节假日。 */
    days?: string
  }
  order_by?: { field: string; desc?: boolean }[]
  limit?: number
  options?: Record<string, unknown>
}

export type WidgetKind = 'kpi' | 'line' | 'bar' | 'table' | 'pivot' | 'text' | 'goalProgress'

/** How a crosstab widget spreads its rows. */
export interface PivotSetting {
  /** The query dimension whose values become columns. */
  column: string
  /** Show subtotals and totals, computed again for every viewer. */
  total: boolean
  /** Rows and columns swapped. */
  flipped: boolean
}

export type Height = 'S' | 'M' | 'L'

export interface Widget {
  goalRef?: string
  id: string
  kind: WidgetKind
  title: string
  query?: SemanticQuery
  text?: string
  layout: { w: number; h: Height; page?: string; box?: { x: number; y: number; rows: number } }
  followTime: boolean
  linkage: boolean
  /** Fields brought in from an analysis, computed by the server for each viewer. */
  calculations?: Calculation[]
  /** Only for crosstabs. */
  pivot?: PivotSetting
  /** The dashboard this widget leads to. */
  jump?: { dashboard: string }
}

/** A dashboard to jump to, with the filters that can take over what the viewer looks at. */
export interface JumpTarget {
  title: string
  time: boolean
  dimensions: string[]
}

export interface DashboardSpec {
  title: string
  description: string
  filters: {
    time?: { default: TimeRange }
    dimensions: { dimension: string; default: string[] }[]
  }
  widgets: Widget[]
  /** Minutes between automatic reloads for viewers; 0 or absent for off. */
  autoRefresh?: number
}

export type Status = 'DRAFT' | 'PUBLISHED' | 'CHANGED'
export type Visibility = 'PRIVATE' | 'TENANT'

export interface DashboardSummary {
  id: string
  title: string
  owner: string
  status: Status
  visibility: Visibility
  widgets: number
  canEdit: boolean
  updatedBy: string
  updatedAt: string
}

export interface DashboardView {
  id: string
  owner: string
  visibility: Visibility
  status: Status
  canEdit: boolean
  draft?: DashboardSpec | null
  published?: DashboardSpec | null
  publishedVersion: number
  publishedAt?: string | null
  publishedBy?: string | null
  updatedBy: string
  updatedAt: string
  version: number
  rowFiltered: Record<string, string[]>
  /** Dashboards the widgets lead to, by id; only those the caller can open. */
  jumps?: Record<string, JumpTarget>
}

/** One publish in a dashboard's history. */
export interface VersionSummary {
  number: number
  title: string
  widgets: number
  publishedBy: string
  publishedAt: string
  /** What viewers see now. */
  current: boolean
}

export interface VersionView {
  number: number
  content: DashboardSpec
  publishedBy: string
  publishedAt: string
  current: boolean
  /** Widgets and filters that no longer work, and why. */
  problems: string[]
  rowFiltered: Record<string, string[]>
}

/** One drill-down step: the value clicked and, once resolved, the dimension shown next. */
export interface DrillStep {
  dimension: string
  value: string
  to?: string | null
}

export interface DataView {
  result: QueryResult
  applied: string[]
  ignored: string[]
  timeFollowed: boolean
  /** The drill-down the data was computed with. */
  drill?: { path: DrillStep[]; at: string } | null
  /** Calculated fields left out of this result, and why. */
  notices?: string[]
  /** The crosstab layout of this result; absent when it is shown as plain rows. */
  pivot?: { column: string; rows: string[]; flipped: boolean; summaries: Summary[] } | null
  /** Where the viewer can drill next: values of `from`, shown by any of `to`. */
  options?: { from: string[]; to: string[] } | null
}

export interface QuestionWidget {
  widget?: Widget | null
  clarify?: string | null
  options: string[]
}

/** What the viewer has picked on the filter bar; values are only sent, never the queries. */
export interface FilterState {
  time?: TimeRange
  dimensions: Record<string, string[]>
  linkage: Record<string, string[]>
  /** Drill-down paths by widget id; the viewer's own, never saved. */
  drill?: Record<string, DrillStep[]>
}

export const STATUS_LABEL: Record<Status, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  CHANGED: '已发布 · 有未发布修改',
}

export const VISIBILITY_LABEL: Record<Visibility, string> = {
  PRIVATE: '仅自己',
  TENANT: '全员可见',
}

export const KIND_LABEL: Record<WidgetKind, string> = {
  kpi: '指标卡',
  line: '折线图',
  bar: '柱状图',
  table: '表格',
  pivot: '交叉表',
  text: '文本',
  goalProgress: '目标进度',
}

export const WIDTHS: { w: number; label: string }[] = [
  { w: 3, label: '1/4' },
  { w: 4, label: '1/3' },
  { w: 6, label: '1/2' },
  { w: 8, label: '2/3' },
  { w: 12, label: '整行' },
]

export const HEIGHTS: { h: Height; label: string }[] = [
  { h: 'S', label: '小' },
  { h: 'M', label: '中' },
  { h: 'L', label: '大' },
]

/** Time choices of the filter bar and the widget form. */
export const TIME_OPTIONS: { key: string; label: string; range: TimeRange }[] = [
  { key: 'yesterday', label: '昨天', range: { relative: 'yesterday' } },
  { key: 'last_7', label: '近 7 天', range: { relative: 'last_n_days', n: 7 } },
  { key: 'last_30', label: '近 30 天', range: { relative: 'last_n_days', n: 30 } },
  { key: 'this_week', label: '本周', range: { relative: 'this_week' } },
  { key: 'last_week', label: '上周', range: { relative: 'last_week' } },
  { key: 'last_8w', label: '近 8 周', range: { relative: 'last_n_weeks', n: 8 } },
  { key: 'this_month', label: '本月', range: { relative: 'this_month' } },
  { key: 'last_month', label: '上月', range: { relative: 'last_month' } },
  { key: 'last_6m', label: '近 6 个月', range: { relative: 'last_n_months', n: 6 } },
  { key: 'this_quarter', label: '本季度', range: { relative: 'this_quarter' } },
  { key: 'this_year', label: '今年', range: { relative: 'this_year' } },
]

export const COMPARE_LABEL: Record<string, string> = {
  dod: '日环比',
  wow: '周环比',
  mom: '月环比',
  yoy: '同比',
  /** 紧邻的上一个等长周期，滚动周期的默认环比。 */
  pop: '环比上期',
}

export const GRAIN_LABEL: Record<string, string> = {
  day: '日',
  week: '周',
  month: '月',
  quarter: '季度',
}

/** The key of a range in TIME_OPTIONS, or 'custom'. */
export function timeKey(range: TimeRange | undefined): string {
  if (!range) return ''
  const hit = TIME_OPTIONS.find(
    (o) => o.range.relative === range.relative && (o.range.n ?? null) === (range.n ?? null),
  )
  return hit ? hit.key : 'custom'
}

export function rangeLabel(range: TimeRange | undefined): string {
  if (!range) return '—'
  const hit = TIME_OPTIONS.find((o) => o.key === timeKey(range))
  if (hit) return hit.label
  if (range.relative === 'today') return '今天'
  if (range.relative === 'ytd') return '今年至今'
  if (range.relative === 'last_year') return '去年'
  if (range.relative === 'last_quarter') return '上季度'
  if (range.relative === 'all_records') return '全部记录（按当前状态）'
  if (range.relative === 'last_n_days') return `近 ${range.n ?? ''} 天`
  if (range.relative === 'last_n_weeks') return `近 ${range.n ?? ''} 周`
  if (range.relative === 'last_n_months') return `近 ${range.n ?? ''} 个月`
  if (range.start && range.end) return `${range.start} 至 ${range.end}`
  return range.relative ?? '—'
}

/** The version shown when viewing: published, or the draft of a never-published dashboard. */
export function visibleSpec(v: DashboardView): DashboardSpec | null {
  return v.published ?? v.draft ?? null
}

/** The version the history opens with: the one before the current, which is what people go back to. */
export function firstToPreview(versions: VersionSummary[]): number | null {
  return (versions.find((v) => !v.current) ?? versions.at(0))?.number ?? null
}

/** What to tell the editor after a version was copied into the draft. */
export function restoredNotice(from: VersionView): { ok: boolean; text: string } {
  const done = `已把第 ${from.number} 版写入草稿，其他人看到的内容没有变化。`
  return from.problems.length === 0
    ? { ok: true, text: `${done}核对后点击「发布」生效。` }
    : { ok: false, text: `${done}请先处理以下内容再发布：${from.problems.join('；')}` }
}

/** Starting filter values: the dashboard's defaults. */
export function initialState(spec: DashboardSpec): FilterState {
  const dimensions: Record<string, string[]> = {}
  for (const f of spec.filters.dimensions) dimensions[f.dimension] = [...f.default]
  return { time: spec.filters.time?.default, dimensions, linkage: {}, drill: {} }
}

/** The body of a widget data request. */
export function dataRequest(
  state: FilterState,
  options: { refresh?: boolean; draft?: boolean; widget?: string } = {},
): Record<string, unknown> {
  const body: Record<string, unknown> = {
    dimensions: state.dimensions,
    linkage: state.linkage,
  }
  if (state.time) body.time = state.time
  if (options.refresh) body.refresh = true
  if (options.draft) body.draft = true
  const path = options.widget ? state.drill?.[options.widget] : undefined
  if (path && path.length > 0) body.drill = path.map(plainStep)
  return body
}

/** A drill-down step as requests and links carry it. */
export function plainStep(s: DrillStep): DrillStep {
  return { dimension: s.dimension, value: s.value, ...(s.to ? { to: s.to } : {}) }
}

/**
 * The part of the filter state a stored version can apply: while editing, filters added but not
 * saved yet are left out, since the server only accepts filters the stored dashboard has.
 */
export function stateFor(state: FilterState, stored: DashboardSpec): FilterState {
  const dims = new Set(stored.filters.dimensions.map((f) => f.dimension))
  const linkable = linkableDimensions(stored)
  const widgets = new Set(stored.widgets.map((w) => w.id))
  return {
    time: stored.filters.time ? state.time : undefined,
    dimensions: Object.fromEntries(Object.entries(state.dimensions).filter(([k]) => dims.has(k))),
    linkage: Object.fromEntries(Object.entries(state.linkage).filter(([k]) => linkable.has(k))),
    drill: Object.fromEntries(Object.entries(state.drill ?? {}).filter(([k]) => widgets.has(k))),
  }
}

/** Clicking a value: select it, replace another value of the same dimension, or clear it. */
export function toggleLinkage(
  linkage: Record<string, string[]>,
  dimension: string,
  value: string,
): Record<string, string[]> {
  const current = linkage[dimension]
  if (current?.length === 1 && current[0] === value) return withoutKey(linkage, dimension)
  return { ...linkage, [dimension]: [value] }
}

/** A copy of a record without one key. */
export function withoutKey<T>(record: Record<string, T>, key: string): Record<string, T> {
  return Object.fromEntries(Object.entries(record).filter(([k]) => k !== key))
}

/** Dimensions widgets may be clicked on (those that allow linkage). */
export function linkableDimensions(spec: DashboardSpec): Set<string> {
  const out = new Set<string>()
  for (const w of spec.widgets) {
    if (w.linkage && w.query) for (const d of w.query.dimensions) out.add(d.dimension)
  }
  return out
}

/** The widget kind for an answer's chart suggestion. */
export function kindForChart(chart: ChartSpec | undefined, query: SemanticQuery): WidgetKind {
  const t = chart?.type
  if (t === 'line' || t === 'bar' || t === 'kpi' || t === 'table') {
    if (t === 'kpi' && (query.metrics.length !== 1 || query.dimensions.length > 0)) return 'table'
    if (t === 'bar' && query.dimensions.length === 0)
      return query.metrics.length === 1 ? 'kpi' : 'table'
    if (t === 'line' && !query.time?.grain) return 'table'
    return t
  }
  return query.dimensions.length > 0 ? 'bar' : query.metrics.length === 1 ? 'kpi' : 'table'
}

export function defaultLayout(kind: WidgetKind): Widget['layout'] {
  if (kind === 'kpi') return { w: 3, h: 'S' }
  if (kind === 'line' || kind === 'bar') return { w: 6, h: 'M' }
  return { w: 12, h: kind === 'text' ? 'S' : 'M' }
}

/** Whether a query's rows come in time order. */
function timeOrdered(query: SemanticQuery | undefined): boolean {
  const first = query?.order_by?.at(0)
  return !!query?.time?.grain && first?.field === 'period' && !first.desc
}

/**
 * Why a widget kind cannot show calculated fields, or null: lines draw running totals and moving
 * averages, bars a ranking; tables and crosstabs show any. The server checks the same.
 */
export function calculationProblem(
  kind: WidgetKind,
  calculations: Calculation[],
  query: SemanticQuery,
): string | null {
  if (calculations.length === 0 || kind === 'table' || kind === 'pivot') return null
  if (kind === 'line') {
    const series = query.dimensions.at(0)?.dimension ?? null
    return timeOrdered(query) && lineFields(calculations, series).length
      ? null
      : '折线图中的计算字段需要包含按时间升序计算的累计或移动平均，拆分维度时按同一维度分组'
  }
  if (kind === 'bar')
    return query.dimensions.length === 1 && !query.time?.grain && rankField(calculations)
      ? null
      : '柱状图中的计算字段需要包含不分组的降序排名，并且只有 1 个维度'
  return '计算字段不能在指标卡或文本组件中展示'
}

function comparesFields(node?: FilterNode): boolean {
  if (!node) return false
  return Boolean(
    node.op?.endsWith('_field') || node.and?.some(comparesFields) || node.or?.some(comparesFields),
  )
}

/** 这些计算无法还原成告警或分析台使用的基础指标。 */
export function specialMeasure(q: SemanticQuery): string | null {
  if (comparesFields(q.filters)) return '逐行字段比较'
  if (q.derived?.some((d) => d.name.startsWith('converted_'))) return '单位换算'
  if (q.derived?.some((d) => d.name === 'per_quantity')) return '按指定数量换算'
  if (q.derived?.some((d) => d.name === 'calculated_value')) return '合计间运算'
  const projected = q.metrics.find((m) => m.projection)?.projection
  if (projected?.operation === 'weighted_price') return '加权均价'
  if (projected?.operation === 'row_cost') return '逐行计价'
  if (projected)
    return projected.operation === 'average'
      ? '临时均值'
      : projected.operation === 'subset'
        ? '条件子集'
        : '临时计算'
  if (q.time?.range?.relative === 'all_records') return '全部记录的当前状态'
  return null
}

function preserveReason(q: SemanticQuery): string | null {
  const special = specialMeasure(q)
  if (special) return special
  if (q.version !== 'semq/v1' && q.version !== 'sq/1') return '未知查询格式'
  if (
    q.metrics.some((m) => m.caliber || m.alias) ||
    q.dimensions.some((d) => d.alias || d.level) ||
    q.dataset
  )
    return '指定的数据或口径'
  if (
    timeKey(q.time?.range) === 'custom' ||
    q.time?.range?.last_year ||
    q.time?.field ||
    q.time?.timezone ||
    q.time?.calendar
  )
    return '指定的时间范围或日历'
  if ((q.time?.compare?.length ?? 0) > 1 || (q.order_by?.length ?? 0) > 1) return '多项对比或排序'
  return null
}

/** A widget from a 问数 answer. The server assigns the id and generates a blank title. */
export function widgetFromAnswer(
  query: SemanticQuery,
  chart: ChartSpec | undefined,
  title: string,
  calculations: Calculation[] = [],
  pivot?: PivotSetting,
): Widget {
  const wanted = kindForChart(chart, query)
  const plain = calculationProblem(wanted, calculations, query) ? 'table' : wanted
  const kind = pivot ? 'pivot' : query.metrics.some((m) => m.projection) ? 'table' : plain
  return {
    ...(pivot ? { pivot } : {}),
    ...(calculations.length > 0 ? { calculations } : {}),
    id: 'new',
    kind,
    title: title.trim(),
    query: query.time ? query : { ...query, time: {} },
    layout: defaultLayout(kind),
    followTime: Boolean(query.time?.range?.relative && query.time.range.relative !== 'all_records'),
    linkage: true,
  }
}

export function newWidgetId(widgets: Widget[]): string {
  const taken = new Set(widgets.map((w) => w.id))
  let i = widgets.length + 1
  while (taken.has(`w${i}`)) i++
  return `w${i}`
}

export function moveWidget(widgets: Widget[], index: number, delta: number): Widget[] {
  const to = index + delta
  if (index < 0 || index >= widgets.length || to < 0 || to >= widgets.length) return widgets
  const next = [...widgets]
  const [w] = next.splice(index, 1)
  if (w) next.splice(to, 0, w)
  return next
}

export function replaceWidget(widgets: Widget[], w: Widget): Widget[] {
  const i = widgets.findIndex((x) => x.id === w.id)
  return i < 0 ? [...widgets, w] : widgets.map((x) => (x.id === w.id ? w : x))
}

export function copyWidget(widgets: Widget[], index: number): Widget[] {
  const source = widgets.at(index)
  if (!source) return widgets
  const next = [...widgets]
  next.splice(index + 1, 0, {
    ...source,
    id: newWidgetId(widgets),
    title: `${source.title}（副本）`,
  })
  return next
}

/**
 * The widget form: everything a user picks in the add-widget dialog. Conditions are "dimension
 * is one of values".
 */
export interface WidgetForm {
  kind: WidgetKind
  title: string
  metrics: string[]
  dimensions: string[]
  time: string
  grain: string
  compare: string
  conditions: { dimension: string; values: string[] }[]
  sortDesc: boolean
  limit: string
  followTime: boolean
  linkage: boolean
  text: string
  layout: Widget['layout']
  /** Crosstabs only: the column dimension (the last one unless picked) and how it is shown. */
  pivotColumn: string
  pivotTotal: boolean
  pivotFlipped: boolean
  /** The dashboard to jump to; empty for none. */
  jump: string
  /** Parts of the query the form does not edit (filters it cannot show, derived metrics). */
  keep?: Pick<SemanticQuery, 'derived' | 'having' | 'options'> & {
    rawFilters?: FilterNode
    /** 只看哪类日期，表单不能修改。 */
    days?: string
    /** The change of the first metric the rows are ranked by, as in 环比下降最多. */
    changeSort?: string
    /** A crosstab's order, which the form does not edit. */
    pivotSort?: SemanticQuery['order_by']
  }
  /**
   * The query and calculated fields of a widget made in an analysis. Sorting, row limit and
   * dimensions all change what the fields mean, so the form does not edit them.
   */
  source?: Required<Pick<Widget, 'query' | 'calculations'>>
  /** 原始查询在表单中不能无损表示。只保留展示属性修改。 */
  preserved?: { widget: Widget; reason: string }
}

export function emptyForm(kind: WidgetKind = 'bar'): WidgetForm {
  return {
    kind,
    title: '',
    metrics: [],
    dimensions: [],
    time: 'auto',
    grain: kind === 'line' ? 'week' : '',
    compare: '',
    conditions: [],
    sortDesc: true,
    limit: '',
    followTime: false,
    linkage: true,
    text: '',
    layout: defaultLayout(kind),
    pivotColumn: '',
    pivotTotal: true,
    pivotFlipped: false,
    jump: '',
  }
}

/** The dimension spread over a crosstab's columns: the one picked, else the last. */
export function pivotColumnOf(f: WidgetForm): string {
  return f.dimensions.includes(f.pivotColumn) ? f.pivotColumn : (f.dimensions.at(-1) ?? '')
}

function pivotOf(f: WidgetForm): Pick<Widget, 'pivot'> {
  if (f.kind !== 'pivot') return {}
  return {
    pivot: { column: pivotColumnOf(f), total: f.pivotTotal, flipped: f.pivotFlipped },
  }
}

const RANGE_BY_KEY = new Map(TIME_OPTIONS.map((o) => [o.key, o.range]))

/** The conditions of a filter that all must hold; null when some are alternatives. */
export function leaves(n: FilterNode | undefined): FilterLeaf[] | null {
  if (!n) return []
  if (n.field) return [{ field: n.field, op: n.op ?? '', value: n.value }]
  if (n.or) return null
  const out: FilterLeaf[] = []
  for (const c of n.and ?? []) {
    const l = leaves(c)
    if (l === null) return null
    out.push(...l)
  }
  return out
}

/** The columns that say how much a metric changed since the compared period. */
function changeColumns(metric: string, compare: string): string[] {
  if (!metric || !compare) return []
  return [
    `${metric}_${compare}`,
    `${metric}_${compare}_diff`,
    `${metric}_delta`,
    `${metric}_share_${compare}_diff`,
    `metric_ratio_${compare}`,
    `metric_ratio_${compare}_diff`,
  ]
}

/** The names a calculated column is used by: its own, and its change since the compared period. */
function namesOf(d: { name: string }, compare: string): string[] {
  return [d.name, `${d.name}_${compare}`, `${d.name}_${compare}_diff`]
}

/** Whether a condition uses one of the fields. */
function usesField(node: FilterNode | undefined, fields: string[]): boolean {
  if (!node) return false
  if (node.and || node.or) return (node.and ?? node.or ?? []).some((n) => usesField(n, fields))
  return fields.includes(node.field ?? '')
}

/** The form for an existing widget; conditions the form cannot show are kept as they are. */
export function widgetToForm(w: Widget): WidgetForm {
  const f = emptyForm(w.kind)
  const q = w.query
  f.title = w.title
  f.text = w.text ?? ''
  f.layout = w.layout
  f.followTime = w.followTime
  f.linkage = w.linkage
  f.jump = w.jump?.dashboard ?? ''
  if (w.pivot) {
    f.pivotColumn = w.pivot.column
    f.pivotTotal = w.pivot.total
    f.pivotFlipped = w.pivot.flipped
  }
  if (!q) return f
  const reason = preserveReason(q)
  if (reason) {
    f.preserved = { widget: w, reason }
    return f
  }
  if (w.calculations?.length) f.source = { query: q, calculations: w.calculations }
  f.metrics = q.metrics.map((m) => m.metric)
  f.dimensions = q.dimensions.map((d) => d.dimension)
  const key = timeKey(q.time?.range)
  f.time = key || 'auto'
  if (f.time === 'auto') f.followTime = false
  f.grain = q.time?.grain ?? ''
  f.compare = q.time?.compare?.[0] ?? ''
  const ls = leaves(q.filters)
  if (ls !== null && ls.every((l) => l.op === 'in' || l.op === 'eq')) {
    f.conditions = ls.map((l) => ({
      dimension: l.field,
      values: Array.isArray(l.value) ? l.value.map(String) : [String(l.value)],
    }))
  } else {
    f.keep = { rawFilters: q.filters }
  }
  f.keep = { ...f.keep, derived: q.derived, having: q.having, options: q.options }
  if (q.time?.days) f.keep.days = q.time.days
  const sort = q.order_by?.at(0)
  if (sort) f.sortDesc = sort.desc ?? false
  if (sort && changeColumns(f.metrics[0] ?? '', f.compare).includes(sort.field))
    f.keep.changeSort = sort.field
  f.limit = q.limit ? String(q.limit) : ''
  if (w.kind === 'pivot') f.keep.pivotSort = q.order_by
  return f
}

/** Checks the form against the same rules the server applies; returns a message or null. */
export function formError(f: WidgetForm): string | null {
  if (f.title.length > 64) return '标题最多 64 个字'
  if (f.preserved) return null
  if (f.kind === 'text') {
    if (!f.text.trim()) return '请输入文本内容'
    return f.text.length > 2000 ? '文本最多 2000 字' : null
  }
  if (f.kind === 'pivot' && f.pivotTotal && f.keep?.having)
    return '按指标条件筛选后无法重新计算小计，请取消「显示小计和合计」'
  if (f.source) return calculationProblem(f.kind, f.source.calculations, f.source.query)
  const m = f.metrics.length
  const d = f.dimensions.length
  if (m === 0) return '请选择指标'
  if (f.time !== 'auto' && !RANGE_BY_KEY.has(f.time)) return '请选择时间范围'
  if (f.kind === 'kpi' && (m !== 1 || d !== 0)) return '指标卡需要 1 个指标、不带维度'
  if (f.kind === 'line' && (m > 3 || d > 1)) return '折线图需要 1–3 个指标、最多 1 个维度'
  if (f.kind === 'line' && !GRAIN_LABEL[f.grain]) return '折线图需要选择按日、周、月或季度'
  if (f.kind === 'bar' && (m > 3 || d < 1 || d > 2)) return '柱状图需要 1–3 个指标、1–2 个维度'
  if (f.kind === 'table' && (m > 5 || d > 3)) return '表格需要 1–5 个指标、最多 3 个维度'
  if (f.kind === 'pivot' && (m > 5 || d < 1 || d > 4))
    return '交叉表需要 1–5 个指标、1 个列维度和最多 3 个行维度'
  if (new Set(f.metrics).size !== m || new Set(f.dimensions).size !== d) return '指标或维度重复'
  if (f.conditions.some((c) => !c.dimension || c.values.length === 0))
    return '条件需要选择维度和取值'
  if (f.kind !== 'pivot' && f.limit && !/^[1-9]\d{0,2}$/.test(f.limit)) return '条数为 1–999 的整数'
  return null
}

/** A condition tree without the leaves on some fields; null when nothing is left. */
function withoutFields(node: FilterNode, fields: Set<string>): FilterNode | null {
  if (!node.and && !node.or) return fields.has(node.field ?? '') ? null : node
  const left = (node.and ?? node.or ?? []).flatMap((n) => withoutFields(n, fields) ?? [])
  if (left.length === 0) return null
  return node.and ? { and: left } : { or: left }
}

/** The widget for a valid form. */
export function formToWidget(f: WidgetForm, id: string): Widget {
  if (f.preserved) return { ...f.preserved.widget, id, title: f.title.trim(), layout: f.layout }
  const base: Pick<Widget, 'id' | 'kind' | 'title' | 'layout' | 'pivot' | 'jump'> = {
    id,
    kind: f.kind,
    title: f.title.trim(),
    layout: f.layout,
    ...pivotOf(f),
  }
  if (f.kind === 'text') {
    return { ...base, text: f.text, followTime: false, linkage: false }
  }
  if (f.jump) base.jump = { dashboard: f.jump }
  const followTime = f.time !== 'auto' && f.followTime
  if (f.source) return { ...base, ...f.source, followTime, linkage: f.linkage }
  const query: SemanticQuery = {
    version: 'semq/v1',
    metrics: f.metrics.map((metric) => ({ metric })),
    dimensions: f.dimensions.map((dimension) => ({ dimension })),
  }
  const time: NonNullable<SemanticQuery['time']> =
    f.time === 'auto' ? {} : { range: RANGE_BY_KEY.get(f.time) }
  if (f.grain && (f.kind === 'line' || f.kind === 'table' || f.kind === 'pivot'))
    time.grain = f.grain
  // A calculation goes away with its metric, and so do the conditions on it.
  const derived = f.keep?.derived ?? []
  const gone = derived.filter((d) => {
    const args =
      /^(?:share|daily|vs_average|rank_top|rank_bottom|ratio|falls|rises|delta)\((.+)\)$/.exec(
        d.expr ?? '',
      )?.[1]
    const used = args?.split(',').map((a) => a.trim()) ?? []
    return used.some((a) => !/^\d+$/.test(a) && !f.metrics.includes(a))
  })
  const goneNames = new Set(gone.flatMap((d) => namesOf(d, f.compare)))
  // 按变化筛选或排名的表格和柱状图要保留对比方式，否则条件引用的列不存在。
  const changed = f.metrics
    .flatMap((m) => changeColumns(m, f.compare))
    .filter((c) => !goneNames.has(c))
  const changeSort = changed.includes(f.keep?.changeSort ?? '') ? f.keep?.changeSort : undefined
  if (f.compare && (f.kind === 'kpi' || changeSort || usesField(f.keep?.having, changed)))
    time.compare = [f.compare]
  if (f.keep?.days) time.days = f.keep.days
  query.time = time
  const conditions: FilterNode[] = f.conditions.map((c) => ({
    field: c.dimension,
    op: 'in',
    value: c.values,
  }))
  const raw = f.keep?.rawFilters
  const all = raw ? [raw, ...conditions] : conditions
  if (all.length === 1) query.filters = all[0]
  if (all.length > 1) query.filters = { and: all }
  if (f.kind === 'bar' || f.kind === 'table') {
    if (f.metrics[0]) query.order_by = [{ field: f.metrics[0], desc: f.sortDesc }]
    if (f.limit) query.limit = Number(f.limit)
  }
  if (f.kind === 'pivot') {
    const columns = [...f.metrics, ...f.dimensions, ...(time.grain ? ['period'] : [])]
    const sort = f.keep?.pivotSort?.filter((o) => columns.includes(o.field)) ?? []
    // 按时间拆分时先后顺序比大小更重要。
    const first = time.grain ? { field: 'period', desc: false } : null
    const byMetric = { field: f.metrics[0] ?? '', desc: true }
    query.order_by = sort.length ? sort : [first ?? byMetric]
    if (f.limit) query.limit = Number(f.limit)
  }
  const kept = derived.filter((d) => !gone.includes(d))
  if (kept.length) query.derived = kept
  // 展示两个指标的比例时，按比例排序，而不是按分子。
  const ratio = kept.find((d) => d.expr?.startsWith('ratio('))
  if (ratio?.name && query.order_by && f.kind !== 'pivot')
    query.order_by = [{ field: ratio.name, desc: f.sortDesc }]
  if (changeSort && query.order_by) query.order_by = [{ field: changeSort, desc: f.sortDesc }]
  if (f.keep?.having) {
    const having = withoutFields(f.keep.having, goneNames)
    if (having) query.having = having
  }
  return { ...base, query, followTime, linkage: f.linkage }
}

/** What a result is about: the shares, daily averages or ratio if asked for, else the metrics. */
export function askedColumns(columns: Column[]): Column[] {
  const calculated = columns.filter(
    (c) => c.role === 'derived' && /^expr:(?:share|daily|ratio)\(/.test(c.ref ?? ''),
  )
  return calculated.length ? calculated : columns.filter((c) => c.role === 'metric')
}

/** How much what a result is about changed: a ratio's own change rather than its metrics'. */
export function askedChanges(columns: Column[]): Column[] {
  const changes = columns.filter((c) => c.role === 'compare')
  const asked = new Set(askedColumns(columns).map((c) => c.ref))
  const own = changes.filter((c) => c.ref && asked.has(c.ref))
  return own.length ? own : changes
}

/** The chart drawn for a widget's result, with its calculated fields, and what is not drawn. */
export function chartView(
  w: Widget,
  result: QueryResult,
): { spec: ChartSpec; note: string | null } | null {
  const spec = chartFor(w, result)
  if (!spec) return null
  const calculations = w.calculations ?? []
  // 排名用横向条形图按名次展示，其余柱状图不变。
  const ranked = spec.type === 'bar' && !spec.series && rankField(calculations)
  return withCalculations(
    ranked ? { ...spec, type: 'hbar' } : spec,
    result,
    calculations,
    timeOrdered(w.query),
  )
}

/** The chart of a widget's own metrics. */
export function chartFor(w: Widget, result: QueryResult): ChartSpec | null {
  if (w.kind !== 'line' && w.kind !== 'bar') return null
  const dims = result.columns.filter((c) => c.role === 'dimension').map((c) => c.name)
  const asked = askedColumns(result.columns)
  const metrics = asked.map((c) => c.name)
  const percent = asked.some((c) => c.role === 'derived' && c.format === 'percent')
  const time = result.columns.find((c) => c.role === 'time')?.name ?? null
  if (w.kind === 'line') {
    if (!time) return null
    return { type: 'line', x: time, y: metrics, series: dims[0] ?? null, percent }
  }
  if (!dims[0]) return null
  return { type: 'bar', x: dims[0], y: metrics, series: dims[1] ?? null, percent }
}

/** 组件达到自身行数上限且还有更多行时的说明，没有截断时返回 null。 */
export function rowLimitNote(w: Widget, result: QueryResult, hasSummaries = false): string | null {
  if (!result.truncated || w.kind === 'kpi' || w.kind === 'text') return null
  if (w.kind === 'pivot')
    return `只显示前 ${result.rows.length} 个分组${hasSummaries ? '，小计和合计仍按全部数据计算' : ''}`
  const shown = `只显示前 ${result.rows.length} 行`
  // 柱状图的前 N 项和计算字段的前 N 行是组件自身的设置，只陈述事实。
  if (w.kind === 'bar' || w.calculations) return shown
  if (w.kind === 'line') return `${shown}，部分日期可能未显示，请缩短时间范围或减少拆分`
  return `${shown}，缩小筛选范围可查看其余数据`
}

/** The dimension key behind a result column (columns carry "dim:area" references). */
export function dimensionOf(column: Column | undefined): string | null {
  const ref = column?.ref
  return ref?.startsWith('dim:') ? ref.slice(4) : null
}

/** A KPI card's figures: the value, and the change against the comparison period if asked. */
export function kpiFigures(result: QueryResult): {
  value: unknown
  metric: Column | null
  change: unknown
  changeColumn: Column | null
} {
  const row = result.rows.at(0) ?? {}
  const metric = askedColumns(result.columns)[0] ?? null
  const changeColumn = askedChanges(result.columns)[0] ?? null
  return {
    value: metric ? row[metric.name] : null,
    metric,
    change: changeColumn ? row[changeColumn.name] : null,
    changeColumn,
  }
}

/** A question for 问数 that follows up on a widget. */
export function followUpQuestion(
  w: Widget,
  state: FilterState,
  resolved?: ResolvedTimePeriod | null,
): string {
  const range = rangeLabel(
    (state.time && w.followTime ? state.time : w.query?.time?.range) ?? resolved ?? undefined,
  )
  const picked = Object.values({ ...state.dimensions, ...state.linkage })
    .filter((v) => v.length > 0)
    .map((v) => v.join('、'))
    .join('、')
  const subject = w.title || '这个指标'
  const only = DAY_LABEL[w.query?.time?.days ?? ''] ?? ''
  return `为什么${range === '—' ? '' : range}${only}${picked}${subject}变化了？`
}

/** Short time stamp for a widget footer. */
export function clock(at: Date): string {
  return `${String(at.getHours()).padStart(2, '0')}:${String(at.getMinutes()).padStart(2, '0')}`
}
