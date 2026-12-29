import {
  TIME_OPTIONS,
  rangeLabel as namedRange,
  type SemanticQuery,
  type TimeRange,
} from './dashboard'
import { lineFields, rankField } from './calculationCharts'
import type { ChartSpec, Column, QueryResult } from './types'

// ------------------------------------------------------------------ types (mirror the backend)

export interface PanelDataset {
  key: string
  name: string
  domain: string
}

export interface PanelMetric {
  key: string
  name: string
  domain: string
  domainName: string
  type: 'atomic' | 'composite' | string
  unit: string
  format: string
  additive: boolean
  description: string
  datasets: string[]
}

export interface PanelDimension {
  key: string
  name: string
  domain: string
  parent: string | null
  child: string | null
  datasets: string[]
}

export interface FieldPanel {
  datasets: PanelDataset[]
  metrics: PanelMetric[]
  dimensions: PanelDimension[]
  grains: string[]
}

export type FilterOp = 'in' | 'not_in' | 'like'
export type ConditionOp = 'gt' | 'gte' | 'lt' | 'lte' | 'between'
export type ChartKind =
  'auto' | 'table' | 'pivot' | 'kpi' | 'bar' | 'hbar' | 'stacked' | 'line' | 'pie'

export interface LayoutFilter {
  dimension: string
  op: FilterOp
  values: string[]
}

export interface LayoutCondition {
  metric: string
  op: ConditionOp
  values: number[]
}

export interface LayoutTime {
  grain?: string | null
  range?: TimeRange | null
  compare?: string | null
}

export interface Calculation {
  label: string
  metric: string
  op: string
  by: string[]
  window?: number | null
}
export interface Summary {
  keys: string[]
  rows: Record<string, unknown>[]
}
export interface AnalysisLayout {
  calculations?: Calculation[]
  dataset?: string | null
  metrics: string[]
  rows: string[]
  column?: string | null
  time: LayoutTime
  filters: LayoutFilter[]
  conditions: LayoutCondition[]
  sort?: { by: string; desc: boolean } | null
  limit: number
  total: boolean
  chart: ChartKind
}

export interface AnalysisRun {
  summaries?: Summary[]
  query: SemanticQuery
  result: QueryResult
}

export interface AnalysisSummary {
  id: string
  title: string
  description: string
  owner: string
  shared: boolean
  layout: AnalysisLayout
  updatedAt: string
  mine: boolean
}

export interface OpenedAnalysis {
  id: string
  title: string
  description: string
  owner: string
  shared: boolean
  layout: AnalysisLayout
  dropped: string[]
  updatedAt: string
  editable: boolean
}

export interface SaveAnalysis {
  title: string
  description: string
  layout: AnalysisLayout
  shared: boolean
  updatedAt?: string
}

// ------------------------------------------------------------------ labels and limits

export const MAX_METRICS = 10
export const MAX_ROWS = 3
export const MAX_FILTERS = 20
export const MAX_CONDITIONS = 5
export const MAX_PIVOT_COLUMNS = 50
export const MAX_PIE_ROWS = 12
export const MAX_HISTORY = 20
export const LIMITS = [10, 20, 50, 100, 500, 1000]
/** Name of the time column in results. */
export const PERIOD = 'period'

export const GRAIN_LABEL: Record<string, string> = {
  day: '日',
  week: '周',
  month: '月',
  quarter: '季',
  year: '年',
}

export const COMPARE_LABEL: Record<string, string> = {
  yoy: '同比',
  mom: '月环比',
  wow: '周环比',
  pop: '环比上期',
}

export const FILTER_OP_LABEL: Record<FilterOp, string> = {
  in: '属于',
  not_in: '不属于',
  like: '包含',
}

export const CONDITION_OP_LABEL: Record<ConditionOp, string> = {
  gt: '大于',
  gte: '大于等于',
  lt: '小于',
  lte: '小于等于',
  between: '介于',
}

export const CALCULATION_LABEL: Record<string, string> = {
  sum: '求和',
  avg: '平均值',
  min: '最小值',
  max: '最大值',
  count: '非空计数',
  running: '累计求和',
  moving: '移动平均',
  lag: '上一行',
  rank: '降序排名',
  share: '组内占比',
  fixed: '固定粒度（LOD）',
}

/** 「GMV · 组内占比 · 大区」，用于分析台和看板组件的字段清单。 */
export function describeCalculation(c: Calculation, name: (key: string) => string): string {
  const by = c.by.map((k) => (k === PERIOD ? '时间' : name(k))).join(' / ') || '全部'
  return `${name(c.metric)} · ${CALCULATION_LABEL[c.op] ?? c.op} · ${by}`
}

export const CHART_LABEL: Record<ChartKind, string> = {
  auto: '自动',
  table: '表格',
  pivot: '交叉表',
  kpi: '指标卡',
  bar: '柱状图',
  hbar: '条形图',
  stacked: '堆叠柱状图',
  line: '折线图',
  pie: '饼图',
}

/** Chart choices in the picker, after 自动. */
export const CHARTS: Exclude<ChartKind, 'auto'>[] = [
  'table',
  'pivot',
  'kpi',
  'bar',
  'hbar',
  'stacked',
  'line',
  'pie',
]

/** Time range choices: the dashboard's plus a few longer ones. */
export const RANGES: { key: string; label: string; range: TimeRange }[] = [
  ...TIME_OPTIONS,
  { key: 'last_quarter', label: '上季度', range: { relative: 'last_quarter' } },
  { key: 'last_12m', label: '近 12 个月', range: { relative: 'last_n_months', n: 12 } },
  { key: 'last_year', label: '去年', range: { relative: 'last_year' } },
]

/** 新分析不预填时间，按服务端的指标口径与分析方式决定范围。 */
export function blankLayout(): AnalysisLayout {
  return {
    dataset: null,
    metrics: [],
    rows: [],
    column: null,
    time: { grain: null, range: null, compare: null },
    filters: [],
    conditions: [],
    sort: null,
    limit: 100,
    total: false,
    chart: 'auto',
  }
}

/** 未选时间和预设外的相对时间，均不能冒充自定义起止日期。 */
export function rangeKey(range: TimeRange | null | undefined): string {
  if (!range) return 'auto'
  const hit = RANGES.find(
    (o) => o.range.relative === range.relative && (o.range.n ?? null) === (range.n ?? null),
  )
  return hit ? hit.key : range.relative ? 'original' : 'custom'
}

export function rangeLabel(range: TimeRange | null | undefined): string {
  const key = rangeKey(range)
  if (key === 'auto') return '按业务自动'
  if (key === 'original' && range) return namedRange(range)
  if (key !== 'custom') return RANGES.find((o) => o.key === key)?.label ?? key
  return `${range?.start ?? '?'} 至 ${range?.end ?? '?'}`
}

// ------------------------------------------------------------------ fields

const metricOf = (f: FieldPanel, key: string) => f.metrics.find((m) => m.key === key)
const dimensionOf = (f: FieldPanel, key: string) => f.dimensions.find((d) => d.key === key)

export const metricName = (f: FieldPanel, key: string) => metricOf(f, key)?.name ?? key
export const dimensionName = (f: FieldPanel, key: string) => dimensionOf(f, key)?.name ?? key

/**
 * Why a dimension cannot go with the chosen metrics, or null when it can: every dataset a chosen
 * metric is computed on must have the dimension.
 */
export function incompatibleReason(
  f: FieldPanel,
  metrics: string[],
  dimension: string,
): string | null {
  const d = dimensionOf(f, dimension)
  if (!d) return null
  for (const key of metrics) {
    const m = metricOf(f, key)
    for (const ds of m?.datasets ?? []) {
      if (!d.datasets.includes(ds)) {
        const dsName = f.datasets.find((x) => x.key === ds)?.name ?? ds
        return `「${m?.name ?? key}」的数据集「${dsName}」没有「${d.name}」`
      }
    }
  }
  return null
}

/** Fields shown in the panel: narrowed to a dataset and a search text. */
export function panelFields(
  f: FieldPanel,
  dataset: string | null | undefined,
  text: string,
): { metrics: PanelMetric[]; dimensions: PanelDimension[] } {
  const t = text.trim().toLowerCase()
  const match = (name: string, key: string) =>
    !t || name.toLowerCase().includes(t) || key.toLowerCase().includes(t)
  return {
    metrics: f.metrics.filter(
      (m) => (!dataset || m.datasets.includes(dataset)) && match(m.name, m.key),
    ),
    dimensions: f.dimensions.filter(
      (d) => (!dataset || d.datasets.includes(dataset)) && match(d.name, d.key),
    ),
  }
}

/** Metrics grouped by subject domain, in panel order. */
export function byDomain(metrics: PanelMetric[]): [string, PanelMetric[]][] {
  const out = new Map<string, PanelMetric[]>()
  for (const m of metrics) out.set(m.domainName, [...(out.get(m.domainName) ?? []), m])
  return [...out.entries()]
}

// ------------------------------------------------------------------ editing the layout

export function addMetric(l: AnalysisLayout, key: string): AnalysisLayout {
  if (l.metrics.includes(key) || l.metrics.length >= MAX_METRICS) return l
  return { ...l, metrics: [...l.metrics, key] }
}

export function removeMetric(l: AnalysisLayout, key: string): AnalysisLayout {
  return {
    ...l,
    metrics: l.metrics.filter((m) => m !== key),
    conditions: l.conditions.filter((c) => c.metric !== key),
    sort: l.sort?.by === key ? null : l.sort,
  }
}

/** Puts a dimension on the rows (taking it off the column). */
export function addRow(l: AnalysisLayout, dimension: string): AnalysisLayout {
  if (l.rows.includes(dimension) || l.rows.length >= MAX_ROWS) return l
  return {
    ...l,
    rows: [...l.rows, dimension],
    column: l.column === dimension ? null : l.column,
  }
}

/** Puts a dimension on the column (taking it off the rows). */
export function setColumn(l: AnalysisLayout, dimension: string): AnalysisLayout {
  return { ...l, rows: l.rows.filter((r) => r !== dimension), column: dimension }
}

export function removeDimension(l: AnalysisLayout, dimension: string): AnalysisLayout {
  return {
    ...l,
    rows: l.rows.filter((r) => r !== dimension),
    column: l.column === dimension ? null : l.column,
    sort: l.sort?.by === dimension ? null : l.sort,
  }
}

/** Changes the time settings; a grain and a comparison exclude each other. */
export function setTime(l: AnalysisLayout, patch: Partial<LayoutTime>): AnalysisLayout {
  const time = { ...l.time, ...patch }
  if (patch.grain) time.compare = null
  if (patch.compare) time.grain = null
  const sort = !time.grain && l.sort?.by === PERIOD ? null : l.sort
  return { ...l, time, sort }
}

/** Only rows where the dimension has the value. */
export function keepOnly(l: AnalysisLayout, dimension: string, value: string): AnalysisLayout {
  const filters = l.filters.filter((f) => f.dimension !== dimension)
  return { ...l, filters: [...filters, { dimension, op: 'in', values: [value] }] }
}

/** Rows without the value, added to any existing exclusion on the dimension. */
export function exclude(l: AnalysisLayout, dimension: string, value: string): AnalysisLayout {
  const existing = l.filters.find((f) => f.dimension === dimension && f.op === 'not_in')
  const others = l.filters.filter((f) => f !== existing)
  const values = existing ? [...new Set([...existing.values, value])] : [value]
  return { ...l, filters: [...others, { dimension, op: 'not_in', values }] }
}

/** Drills from a value to the level below: the dimension is replaced, the value kept as a filter. */
export function drill(
  l: AnalysisLayout,
  dimension: string,
  value: string,
  child: string,
): AnalysisLayout {
  const kept = keepOnly(l, dimension, value)
  return {
    ...kept,
    rows: l.rows.map((r) => (r === dimension ? child : r)),
    column: l.column === dimension ? child : l.column,
    sort: l.sort?.by === dimension ? null : l.sort,
  }
}

/** Pushes a layout onto the undo stack, keeping the last {@link MAX_HISTORY}. */
export function remember(stack: AnalysisLayout[], l: AnalysisLayout): AnalysisLayout[] {
  return [...stack, l].slice(-MAX_HISTORY)
}

/** What still blocks running the layout, or null. */
export function layoutProblem(f: FieldPanel, l: AnalysisLayout): string | null {
  if (l.metrics.length === 0) return '请至少选择一个指标'
  for (const d of [
    ...l.rows,
    ...(l.column ? [l.column] : []),
    ...l.filters.map((x) => x.dimension),
  ]) {
    const why = incompatibleReason(f, l.metrics, d)
    if (why) return why
  }
  for (const x of l.filters) {
    if (x.values.filter((v) => v.trim()).length === 0)
      return `「${dimensionName(f, x.dimension)}」的筛选还没有选取值`
  }
  for (const c of l.conditions) {
    const need = c.op === 'between' ? 2 : 1
    if (c.values.length !== need || c.values.some((v) => !Number.isFinite(v)))
      return `「${metricName(f, c.metric)}」的条件需要 ${need} 个数值`
  }
  const r = l.time.range
  if (r && !r.relative && (!r.start || !r.end)) return '请填写开始和结束日期'
  if (r && !r.relative && r.start && r.end && r.end < r.start) return '结束日期不能早于开始日期'
  return null
}

/** One line describing a layout, as in the analysis list. */
export function summary(f: FieldPanel | null, l: AnalysisLayout): string {
  const mName = (k: string) => (f ? metricName(f, k) : k)
  const dName = (k: string) => (f ? dimensionName(f, k) : k)
  const split = [
    ...(l.time.grain ? [GRAIN_LABEL[l.time.grain] ?? l.time.grain] : []),
    ...l.rows.map(dName),
    ...(l.column ? [dName(l.column)] : []),
  ]
  const parts = [l.metrics.map(mName).join('、') || '（未选指标）']
  if (split.length) parts.push(`按 ${split.join('、')}`)
  parts.push(rangeLabel(l.time.range))
  if (l.time.compare) parts.push(COMPARE_LABEL[l.time.compare] ?? l.time.compare)
  if (l.filters.length) parts.push(`筛选 ${l.filters.length} 条`)
  return parts.join(' · ')
}

// ------------------------------------------------------------------ charts

/** Why the chart does not fit the layout and result, or null when it does. */
export function chartProblem(
  kind: ChartKind,
  l: AnalysisLayout,
  result: QueryResult | null,
  f: FieldPanel,
): string | null {
  const axes = l.rows.length + (l.time.grain ? 1 : 0)
  const metrics = l.metrics.length
  const additive = l.metrics.every((m) => metricOf(f, m)?.additive ?? false)
  const rows = result?.rows.length ?? 0
  switch (kind) {
    case 'kpi':
      if (axes > 0 || l.column) return '指标卡不能有维度或时间拆分'
      if (metrics > 4) return '指标卡最多显示 4 个指标'
      return null
    case 'line':
      if (!l.time.grain) return '折线图需要按时间拆分（选择时间粒度）'
      if (l.rows.length + (l.column ? 1 : 0) > 1) return '折线图最多再按 1 个维度分系列'
      if (metrics > 4) return '折线图最多 4 个指标'
      return null
    case 'bar':
    case 'hbar':
      if (axes !== 1) return `${CHART_LABEL[kind]}需要 1 个行维度或按时间拆分`
      if (metrics > 4) return `${CHART_LABEL[kind]}最多 4 个指标`
      if (l.column && metrics > 1) return '有列维度时只能显示 1 个指标'
      return null
    case 'stacked':
      if (axes !== 1 || !l.column) return '堆叠柱状图需要 1 个行维度（或时间）和 1 个列维度'
      if (metrics !== 1 || !additive) return '堆叠柱状图需要 1 个可加的指标'
      return null
    case 'pie':
      if (l.rows.length !== 1 || l.column || l.time.grain) return '饼图需要正好 1 个行维度'
      if (metrics !== 1 || !additive) return '饼图需要 1 个可加的指标'
      if (rows > MAX_PIE_ROWS) return `饼图最多 ${MAX_PIE_ROWS} 行，当前 ${rows} 行`
      if (result?.rows.some((r) => Number(r[l.metrics[0] as string]) < 0)) return '饼图不能有负值'
      return null
    case 'pivot':
      return l.column ? null : '交叉表需要列维度'
    default:
      return null
  }
}

/** The chart the workbench picks when left on 自动. */
export function recommend(l: AnalysisLayout, result: QueryResult | null, f: FieldPanel): ChartKind {
  const axes = l.rows.length + (l.time.grain ? 1 : 0)
  if (axes === 0 && !l.column) return chartProblem('kpi', l, result, f) ? 'table' : 'kpi'
  if (l.time.grain && !chartProblem('line', l, result, f)) return 'line'
  if (l.column) return chartProblem('stacked', l, result, f) ? 'pivot' : 'stacked'
  if (axes === 1 && !chartProblem('bar', l, result, f)) {
    if (!l.time.grain && rankField(l.calculations ?? [])) return 'hbar'
    return (result?.rows.length ?? 0) > 20 ? 'hbar' : 'bar'
  }
  return 'table'
}

/** The chart to draw and, when the chosen one does not fit, why the table is shown instead. */
export function effectiveChart(
  l: AnalysisLayout,
  result: QueryResult | null,
  f: FieldPanel,
): { kind: Exclude<ChartKind, 'auto'>; problem: string | null } {
  if (l.chart === 'auto')
    return { kind: recommend(l, result, f) as Exclude<ChartKind, 'auto'>, problem: null }
  const problem = chartProblem(l.chart, l, result, f)
  return problem ? { kind: 'table', problem } : { kind: l.chart, problem: null }
}

/** The spec the chart component draws. */
export function chartSpec(kind: ChartKind, l: AnalysisLayout): ChartSpec {
  const x = l.time.grain ? PERIOD : (l.rows[0] ?? null)
  const series = l.column ?? (l.time.grain ? (l.rows[0] ?? null) : null)
  const y = kind === 'pie' || kind === 'stacked' ? l.metrics.slice(0, 1) : l.metrics
  return { type: kind, x, y, series, percent: false }
}

/** Whether rows come in time order, which running totals and moving averages need as lines. */
export function timeOrdered(l: AnalysisLayout): boolean {
  return !!l.time.grain && (!l.sort || (l.sort.by === PERIOD && !l.sort.desc))
}

/**
 * The chart a dashboard widget can show for this kind, and a note when it differs: dashboards
 * draw indicator cards, lines, bars, tables and crosstabs.
 */
export function widgetChart(
  kind: Exclude<ChartKind, 'auto'>,
  l: AnalysisLayout,
): { spec: ChartSpec; note: string | null } {
  if (kind === 'pivot') return { spec: chartSpec(kind, l), note: null }
  const calculations = l.calculations ?? []
  if (calculations.length) {
    const spec = chartSpec(kind, l)
    if (kind === 'line' && timeOrdered(l) && lineFields(calculations, spec.series).length)
      return { spec, note: null }
    if (kind === 'hbar' && l.rows.length === 1 && !l.column && rankField(calculations))
      return { spec: { ...spec, type: 'bar' }, note: null }
    return {
      spec: { ...chartSpec('table', l), type: 'table' },
      note: '含计算字段的分析在看板中以表格显示。累计和移动平均可以选择折线图、排名可以选择条形图后再添加',
    }
  }
  const mapped: Record<Exclude<ChartKind, 'auto' | 'pivot'>, string> = {
    table: 'table',
    kpi: 'kpi',
    bar: 'bar',
    hbar: 'bar',
    stacked: 'bar',
    pie: 'bar',
    line: 'line',
  }
  const type = mapped[kind]
  const spec = { ...chartSpec(kind, l), type }
  const note =
    type === kind
      ? null
      : `看板暂不支持${CHART_LABEL[kind]}，将以${type === 'bar' ? '柱状图' : '表格'}显示`
  return { spec, note }
}

// ------------------------------------------------------------------ tables

/**
 * The result with a share-of-total column after each additive metric, when a total row came
 * back. Shares are row value ÷ total.
 */
export function withShares(result: QueryResult, l: AnalysisLayout, f: FieldPanel): QueryResult {
  const total = result.total
  if (!total) return result
  const columns: Column[] = []
  for (const c of result.columns) {
    columns.push(c)
    const key = c.ref?.startsWith('metric:') && c.role === 'metric' ? c.name : null
    if (key && l.metrics.includes(key) && metricOf(f, key)?.additive) {
      columns.push({
        name: `${key}__share`,
        role: 'share',
        label: `${c.label} 占比`,
        format: 'percent',
      })
    }
  }
  const share = (row: Record<string, unknown>) => {
    const out: Record<string, unknown> = { ...row }
    for (const c of columns) {
      if (c.role !== 'share') continue
      const key = c.name.slice(0, -'__share'.length)
      const t = Number(total[key])
      out[c.name] = t && row[key] != null ? Number(row[key]) / t : null
    }
    return out
  }
  return {
    ...result,
    columns,
    rows: result.rows.map(share),
    total: share(total),
  }
}

export interface Pivot {
  /** Columns that identify a line: the row dimensions and the period. */
  keys: Column[]
  /** Values of the column dimension, in first-seen order, at most {@link MAX_PIVOT_COLUMNS}. */
  values: string[]
  rawValues?: unknown[]
  /** Metric columns repeated under each value. */
  metrics: Column[]
  lines: { key: unknown[]; cells: unknown[][] }[]
  /** Whether column values beyond the limit were left out. */
  cut: boolean
  /** Whether two groups landed in one cell, which happens when masking makes values equal. */
  clash?: boolean
}

/** The result columns that identify a crosstab line: the row dimensions, then the period. */
export function pivotRows(l: AnalysisLayout): string[] {
  return [...l.rows, ...(l.time.grain ? [PERIOD] : [])]
}

/** A long result spread across the column dimension's values. */
export function pivot(result: QueryResult, keyNames: string[], column: string): Pivot {
  const keys = keyNames
    .map((k) => result.columns.find((c) => c.name === k))
    .filter((c): c is Column => !!c)
  const metrics = result.columns.filter((c) => c.role === 'metric' || c.role === 'derived')
  const all = [...new Set(result.rows.map((r) => r[column]))]
  const rawValues = all.slice(0, MAX_PIVOT_COLUMNS)
  const values = rawValues.map((x) => String(x ?? '（空）'))
  const lines = new Map<string, { key: unknown[]; cells: unknown[][] }>()
  const seen = new Set<string>()
  for (const r of result.rows) {
    const key = keys.map((k) => r[k.name])
    const id = JSON.stringify(key)
    const line = lines.get(id) ?? { key, cells: values.map(() => metrics.map(() => null)) }
    const at = rawValues.indexOf(r[column])
    seen.add(JSON.stringify([key, r[column]]))
    if (at >= 0) line.cells[at] = metrics.map((m) => r[m.name] ?? null)
    lines.set(id, line)
  }
  return {
    keys,
    values,
    rawValues,
    metrics,
    lines: [...lines.values()],
    cut: all.length > values.length,
    clash: seen.size < result.rows.length,
  }
}

// ------------------------------------------------------------------ clicking a value

export interface PickAction {
  label: string
  apply: (l: AnalysisLayout) => AnalysisLayout
}

/** What clicking a dimension value offers: only, exclude, and drill when there is a level below. */
export function pickActions(f: FieldPanel, dimension: string, value: string): PickAction[] {
  if (dimension === PERIOD) return []
  const d = dimensionOf(f, dimension)
  const out: PickAction[] = [
    { label: `只看「${value}」`, apply: (l) => keepOnly(l, dimension, value) },
    { label: `排除「${value}」`, apply: (l) => exclude(l, dimension, value) },
  ]
  const child = d?.child
  if (child) {
    out.push({
      label: `下钻到 ${dimensionName(f, child)}`,
      apply: (l) => drill(l, dimension, value, child),
    })
  }
  return out
}

export type MatrixRow = { label: string; total: boolean; values: unknown[] }
export function pivotMatrix(p: Pivot, column: string, summaries: Summary[], flipped: boolean) {
  const lookup = new Map(
    summaries.map((group) => [
      JSON.stringify(group.keys),
      new Map(group.rows.map((r) => [JSON.stringify(group.keys.map((k) => r[k])), r])),
    ]),
  )
  const names = p.keys.map((k) => k.name)
  const columns = [...p.values, ...(summaries.length ? ['合计'] : [])]
  const lines: MatrixRow[] = []
  const cells = (key: unknown[], depth: number) => {
    const group = names.slice(0, depth)
    const get = (by: string[], values: unknown[]) => {
      const row = lookup.get(JSON.stringify(by))?.get(JSON.stringify(values))
      return p.metrics.map((m) => row?.[m.name] ?? null)
    }
    return [
      ...(p.rawValues ?? p.values).map((v) => get([...group, column], [...key, v])),
      get(group, key),
    ]
  }
  function visit(items: Pivot['lines'], level: number) {
    if (level === names.length || !summaries.length) {
      for (const item of items) {
        lines.push({
          label: item.key.map((v) => String(v ?? '—')).join(' / ') || '全部',
          total: false,
          values: [
            ...item.cells,
            ...(summaries.length ? [cells(item.key, names.length).at(-1) ?? []] : []),
          ].flat(),
        })
      }
      return
    }
    const groups = new Map<unknown, Pivot['lines']>()
    for (const item of items) {
      const v = item.key[level]
      const list = groups.get(v) ?? []
      list.push(item)
      groups.set(v, list)
    }
    for (const list of groups.values()) {
      visit(list, level + 1)
      if (level + 1 < names.length) {
        const key = list[0]?.key.slice(0, level + 1) ?? []
        lines.push({
          label: key.join(' / ') + ' 小计',
          total: true,
          values: cells(key, key.length).flat(),
        })
      }
    }
  }
  visit(p.lines, 0)
  if (summaries.length && names.length)
    lines.push({ label: '合计', total: true, values: cells([], 0).flat() })
  if (!flipped) return { headers: columns, lines }
  const width = p.metrics.length
  return {
    headers: lines.map((row) => row.label),
    lines: columns.map((label, i) => ({
      label,
      total: i === columns.length - 1 && summaries.length > 0,
      values: lines.flatMap((row) => row.values.slice(i * width, (i + 1) * width)),
    })),
  }
}
