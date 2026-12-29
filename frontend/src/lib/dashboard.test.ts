import { describe, expect, it } from 'vitest'
import type { QueryResult } from './types'
import {
  calculationProblem,
  chartFor,
  chartView,
  clock,
  copyWidget,
  dataRequest,
  defaultLayout,
  dimensionOf,
  emptyForm,
  firstToPreview,
  followUpQuestion,
  formError,
  formToWidget,
  initialState,
  kindForChart,
  kpiFigures,
  rowLimitNote,
  linkableDimensions,
  moveWidget,
  newWidgetId,
  rangeLabel,
  replaceWidget,
  restoredNotice,
  stateFor,
  timeKey,
  toggleLinkage,
  visibleSpec,
  pivotColumnOf,
  widgetFromAnswer,
  widgetToForm,
  type DashboardSpec,
  type DashboardView,
  type SemanticQuery,
  type VersionSummary,
  type VersionView,
  type Widget,
  type WidgetForm,
} from './dashboard'

const q = (over: Partial<SemanticQuery> = {}): SemanticQuery => ({
  version: 'semq/v1',
  metrics: [{ metric: 'gmv' }],
  dimensions: [],
  time: { range: { relative: 'last_week' } },
  ...over,
})

const widget = (id: string, over: Partial<Widget> = {}): Widget => ({
  id,
  kind: 'bar',
  title: id,
  query: q({ dimensions: [{ dimension: 'channel' }] }),
  layout: { w: 6, h: 'M' },
  followTime: true,
  linkage: true,
  ...over,
})

const spec: DashboardSpec = {
  title: '周报',
  description: '',
  filters: {
    time: { default: { relative: 'last_week' } },
    dimensions: [{ dimension: 'area', default: ['华东'] }],
  },
  widgets: [
    widget('w1'),
    widget('w2', { linkage: false, query: q({ dimensions: [{ dimension: 'area' }] }) }),
  ],
}

const result = (columns: QueryResult['columns'], rows: QueryResult['rows']): QueryResult => ({
  status: 'ok',
  columns,
  rows,
  rowCount: rows.length,
  truncated: false,
  resultId: 'r1',
  warnings: [],
  lineage: { calibers: ['gmv@v1'], datasets: ['ds_trade'], unverified: false },
})

describe('time ranges', () => {
  it('maps ranges to options and labels', () => {
    expect(timeKey({ relative: 'last_n_days', n: 7 })).toBe('last_7')
    expect(timeKey({ relative: 'last_n_days', n: 9 })).toBe('custom')
    expect(timeKey(undefined)).toBe('')
    expect(rangeLabel({ relative: 'last_week' })).toBe('上周')
    expect(rangeLabel({ relative: 'last_n_days', n: 9 })).toBe('近 9 天')
    expect(rangeLabel({ relative: 'last_n_weeks', n: 3 })).toBe('近 3 周')
    expect(rangeLabel({ relative: 'last_n_months', n: 2 })).toBe('近 2 个月')
    expect(rangeLabel({ start: '2026-12-01', end: '2026-12-07' })).toBe('2026-12-01 至 2026-12-07')
    expect(rangeLabel({ relative: 'ytd' })).toBe('今年至今')
    expect(rangeLabel(undefined)).toBe('—')
  })
})

describe('filter state', () => {
  it('starts from the defaults and builds requests', () => {
    const s = initialState(spec)
    expect(s).toEqual({
      time: { relative: 'last_week' },
      dimensions: { area: ['华东'] },
      linkage: {},
      drill: {},
    })
    expect(dataRequest(s)).toEqual({
      time: { relative: 'last_week' },
      dimensions: { area: ['华东'] },
      linkage: {},
    })
    expect(dataRequest({ dimensions: {}, linkage: {} }, { refresh: true, draft: true })).toEqual({
      dimensions: {},
      linkage: {},
      refresh: true,
      draft: true,
    })
    const drilled = {
      dimensions: {},
      linkage: {},
      drill: { w1: [{ dimension: 'area', value: '华东', to: 'province' }], w2: [] },
    }
    expect(dataRequest(drilled, { widget: 'w1' }).drill).toEqual([
      { dimension: 'area', value: '华东', to: 'province' },
    ])
    expect(dataRequest(drilled, { widget: 'w2' }).drill).toBeUndefined()
    expect(dataRequest(drilled).drill).toBeUndefined()
  })

  it('toggles linkage values', () => {
    const a = toggleLinkage({}, 'channel', '直播')
    expect(a).toEqual({ channel: ['直播'] })
    expect(toggleLinkage(a, 'channel', '搜索')).toEqual({ channel: ['搜索'] })
    expect(toggleLinkage(a, 'channel', '直播')).toEqual({})
  })

  it('keeps only filters the stored version has', () => {
    const state = {
      time: { relative: 'yesterday' },
      dimensions: { area: ['华东'], province: ['上海'] },
      linkage: { channel: ['直播'], area: ['华南'] },
    }
    expect(stateFor(state, spec)).toEqual({
      time: { relative: 'yesterday' },
      dimensions: { area: ['华东'] },
      linkage: { channel: ['直播'] },
      drill: {},
    })
    const bare = { ...spec, filters: { dimensions: [] } }
    expect(stateFor(state, bare)).toEqual({
      time: undefined,
      dimensions: {},
      linkage: { channel: ['直播'] },
      drill: {},
    })
  })

  it('lists linkable dimensions', () => {
    expect([...linkableDimensions(spec)]).toEqual(['channel'])
  })
})

describe('widgets from answers', () => {
  it('picks a kind that fits the query', () => {
    const byChannel = q({ dimensions: [{ dimension: 'channel' }] })
    const trend = q({ time: { grain: 'week', range: { relative: 'last_n_weeks', n: 8 } } })
    const chart = (type: string) => ({ type, x: null, y: [], series: null, percent: false })
    expect(kindForChart(chart('bar'), byChannel)).toBe('bar')
    expect(kindForChart(chart('line'), trend)).toBe('line')
    expect(kindForChart(chart('line'), q())).toBe('table')
    expect(kindForChart(chart('kpi'), byChannel)).toBe('table')
    expect(kindForChart(chart('bar'), q())).toBe('kpi')
    expect(kindForChart(chart('bar'), q({ metrics: [{ metric: 'a' }, { metric: 'b' }] }))).toBe(
      'table',
    )
    expect(kindForChart(undefined, byChannel)).toBe('bar')
    expect(kindForChart(undefined, q())).toBe('kpi')
    expect(kindForChart(chart('pie'), q({ metrics: [{ metric: 'a' }, { metric: 'b' }] }))).toBe(
      'table',
    )
    const w = widgetFromAnswer(byChannel, chart('bar'), ' 各渠道 ')
    expect(w).toMatchObject({
      kind: 'bar',
      title: '各渠道',
      layout: { w: 6, h: 'M' },
      followTime: true,
    })
  })

  it('has default sizes', () => {
    expect(defaultLayout('kpi')).toEqual({ w: 3, h: 'S' })
    expect(defaultLayout('table')).toEqual({ w: 12, h: 'M' })
    expect(defaultLayout('text')).toEqual({ w: 12, h: 'S' })
  })
})

describe('layout editing', () => {
  const ws = [widget('w1'), widget('w2'), widget('w3')]
  it('moves, copies and replaces', () => {
    expect(moveWidget(ws, 0, 1).map((w) => w.id)).toEqual(['w2', 'w1', 'w3'])
    expect(moveWidget(ws, 0, -1)).toBe(ws)
    expect(moveWidget(ws, 2, 1)).toBe(ws)
    const copied = copyWidget(ws, 1)
    expect(copied.map((w) => w.id)).toEqual(['w1', 'w2', 'w4', 'w3'])
    expect(copied.at(2)?.title).toBe('w2（副本）')
    expect(copyWidget(ws, 9)).toBe(ws)
    expect(newWidgetId([widget('w2')])).toBe('w3')
    expect(replaceWidget(ws, widget('w2', { title: 'x' })).at(1)?.title).toBe('x')
    expect(replaceWidget(ws, widget('w9')).map((w) => w.id)).toEqual(['w1', 'w2', 'w3', 'w9'])
  })
})

describe('widget form', () => {
  const valid = (over: Partial<WidgetForm>): WidgetForm => ({
    ...emptyForm('bar'),
    metrics: ['gmv'],
    dimensions: ['channel'],
    ...over,
  })

  it('applies the server rules', () => {
    expect(formError(valid({}))).toBeNull()
    expect(formError(valid({ metrics: [] }))).toBe('请选择指标')
    expect(formError(valid({ time: 'nope' }))).toBe('请选择时间范围')
    expect(formError(valid({ kind: 'kpi' }))).toContain('指标卡')
    expect(formError(valid({ kind: 'line', grain: '' }))).toContain('按日、周、月或季度')
    expect(formError(valid({ kind: 'line', grain: 'week', dimensions: ['a', 'b'] }))).toContain(
      '折线图',
    )
    expect(formError(valid({ dimensions: [] }))).toContain('柱状图')
    expect(formError(valid({ kind: 'table', metrics: ['a', 'b', 'c', 'd', 'e', 'f'] }))).toContain(
      '表格',
    )
    expect(formError(valid({ metrics: ['gmv', 'gmv'] }))).toBe('指标或维度重复')
    expect(formError(valid({ conditions: [{ dimension: 'area', values: [] }] }))).toContain('条件')
    expect(formError(valid({ limit: '0' }))).toContain('条数')
    expect(formError(valid({ title: 'x'.repeat(65) }))).toContain('64')
    expect(formError({ ...emptyForm('text'), text: ' ' })).toBe('请输入文本内容')
    expect(formError({ ...emptyForm('text'), text: 'x'.repeat(2001) })).toContain('2000')
    expect(formError({ ...emptyForm('text'), text: '说明' })).toBeNull()
  })

  it('自动组件保留时间对象，不补上周；追问优先使用实际取数区间', () => {
    const form = valid({ followTime: true })
    expect(form.time).toBe('auto')
    const created = formToWidget(form, 'w')
    expect(created.query?.time).toEqual({})
    expect(created.followTime).toBe(false)
    const edited = widgetToForm(created)
    expect(edited.time).toBe('auto')
    expect(formToWidget(edited, 'w')).toEqual(created)
    expect(widgetFromAnswer(q({ time: undefined }), undefined, 'GMV')).toMatchObject({
      query: { time: {} },
      followTime: false,
    })
    const byDate = { start: '2026-01-01', end: '2026-02-14' }
    expect(followUpQuestion(created, initialState(spec), byDate)).toContain(
      '2026-01-01 至 2026-02-14',
    )
    expect(followUpQuestion(widget('w'), initialState(spec), byDate)).toContain('上周')
    const line = formToWidget(valid({ kind: 'line', grain: 'month' }), 'line')
    expect(line.query?.time).toEqual({ grain: 'month' })
    expect(widgetToForm(line)).toMatchObject({ time: 'auto', grain: 'month' })
  })

  it('builds queries', () => {
    const w = formToWidget(
      valid({
        conditions: [{ dimension: 'area', values: ['华东'] }],
        time: 'last_week',
        limit: '10',
        sortDesc: false,
        title: ' 各渠道 ',
      }),
      'w1',
    )
    expect(w.title).toBe('各渠道')
    expect(w.query).toEqual({
      version: 'semq/v1',
      metrics: [{ metric: 'gmv' }],
      dimensions: [{ dimension: 'channel' }],
      time: { range: { relative: 'last_week' } },
      filters: { field: 'area', op: 'in', value: ['华东'] },
      order_by: [{ field: 'gmv', desc: false }],
      limit: 10,
    })
    const kpi = formToWidget(
      valid({ kind: 'kpi', dimensions: [], compare: 'wow', grain: 'week', time: 'last_week' }),
      'k',
    )
    expect(kpi.query?.time).toEqual({ range: { relative: 'last_week' }, compare: ['wow'] })
    const rolling = formToWidget(
      valid({ kind: 'kpi', dimensions: [], compare: 'pop', time: 'last_30' }),
      'r',
    )
    expect(rolling.query?.time?.compare).toEqual(['pop'])
    const line = formToWidget(valid({ kind: 'line', grain: 'week', time: 'last_8w' }), 'l')
    expect(line.query?.time).toEqual({ range: { relative: 'last_n_weeks', n: 8 }, grain: 'week' })
    expect(line.query?.order_by).toBeUndefined()
    const text = formToWidget({ ...emptyForm('text'), text: '说明' }, 't')
    expect(text).toMatchObject({ kind: 'text', text: '说明', followTime: false })
    expect(text.query).toBeUndefined()
  })

  it('keeps the kind of day a widget is limited to', () => {
    const time = { range: { relative: 'last_month' }, days: 'workday' }
    const w = widget('w1', { query: q({ time }) })
    expect(formToWidget(widgetToForm(w), 'w1').query?.time?.days).toBe('workday')
    expect(followUpQuestion(w, { dimensions: {}, linkage: {} })).toContain('上月工作日')
  })

  it('round-trips a widget and keeps what it cannot show', () => {
    const original = formToWidget(
      valid({ conditions: [{ dimension: 'area', values: ['华东', '华南'] }], limit: '5' }),
      'w1',
    )
    const back = formToWidget(widgetToForm(original), 'w1')
    expect(back).toEqual(original)

    const odd = widget('w2', {
      query: q({
        dimensions: [{ dimension: 'channel' }],
        filters: {
          or: [
            { field: 'area', op: 'eq', value: '华东' },
            { field: 'area', op: 'eq', value: '华南' },
          ],
        },
        derived: [{ name: 'x' }],
      }),
    })
    const f = widgetToForm(odd)
    expect(f.conditions).toEqual([])
    expect(f.time).toBe('last_week')
    const rebuilt = formToWidget(
      { ...f, conditions: [{ dimension: 'channel', values: ['直播'] }] },
      'w2',
    )
    expect(rebuilt.query?.filters).toEqual({
      and: [odd.query?.filters, { field: 'channel', op: 'in', value: ['直播'] }],
    })
    expect(rebuilt.query?.derived).toEqual([{ name: 'x' }])
    const over = { field: 'gmv', op: 'gt', value: 100 }
    const share = widgetToForm(
      widget('w4', {
        query: q({
          derived: [{ name: 'gmv_share', expr: 'share(gmv)' }],
          having: { and: [over, { field: 'gmv_share', op: 'gt', value: 0.2 }] },
        }),
      }),
    )
    expect(formToWidget(share, 'w4').query?.derived).toHaveLength(1)
    const other = formToWidget({ ...share, metrics: ['order_cnt'] }, 'w4')
    expect(other.query?.derived).toBeUndefined()
    expect(other.query?.having).toEqual({ and: [over] })
    const divided = widgetToForm(
      widget('w5', {
        kind: 'bar',
        query: q({
          metrics: [{ metric: 'gmv' }, { metric: 'order_cnt' }],
          dimensions: [{ dimension: 'channel' }],
          derived: [{ name: 'metric_ratio', expr: 'ratio(gmv, order_cnt)' }],
          order_by: [{ field: 'metric_ratio', desc: false }],
          limit: 5,
        }),
      }),
    )
    const same = formToWidget(divided, 'w5').query
    expect(same?.order_by).toEqual([{ field: 'metric_ratio', desc: false }])
    expect(same?.derived).toHaveLength(1)
    const single = formToWidget({ ...divided, metrics: ['gmv'] }, 'w5').query
    expect(single?.derived).toBeUndefined()
    expect(single?.order_by).toEqual([{ field: 'gmv', desc: false }])
    const falling = q({
      dimensions: [{ dimension: 'province' }],
      time: { range: { relative: 'last_week' }, compare: ['wow'] },
      derived: [{ name: 'gmv_delta', expr: 'delta(gmv)' }],
      having: { field: 'gmv_wow', op: 'lt', value: 0 },
      order_by: [{ field: 'gmv_delta', desc: false }],
      limit: 5,
    })
    const ranked = widgetToForm(widget('w6', { kind: 'bar', query: falling }))
    const again = formToWidget(ranked, 'w6').query
    expect(again?.time?.compare).toEqual(['wow'])
    expect(again?.order_by).toEqual(falling.order_by)
    expect(again?.having).toEqual(falling.having)
    const shifted = q({
      dimensions: [{ dimension: 'channel' }],
      time: { range: { relative: 'last_week' }, compare: ['wow'] },
      derived: [{ name: 'gmv_share', expr: 'share(gmv)' }],
      having: { field: 'gmv_share_wow_diff', op: 'gt', value: 0 },
      order_by: [{ field: 'gmv_share_wow_diff', desc: true }],
      limit: 3,
    })
    const part = widgetToForm(widget('w8', { kind: 'bar', query: shifted }))
    expect(formToWidget(part, 'w8').query).toMatchObject({
      time: shifted.time,
      order_by: shifted.order_by,
      having: shifted.having,
    })
    const moved = formToWidget({ ...part, metrics: ['order_cnt'] }, 'w8').query
    expect(moved?.having).toBeUndefined()
    expect(moved?.time?.compare).toBeUndefined()
    expect(moved?.order_by).toEqual([{ field: 'order_cnt', desc: true }])
    const ratio = widgetToForm(
      widget('w7', {
        query: q({
          metrics: [{ metric: 'refund' }, { metric: 'gmv' }],
          derived: [
            { name: 'r', expr: 'ratio(refund, gmv)' },
            { name: 's', expr: 'falls(gmv, 2)' },
          ],
        }),
      }),
    )
    expect(formToWidget(ratio, 'w7').query?.derived).toHaveLength(2)
    expect(formToWidget({ ...ratio, metrics: ['gmv'] }, 'w7').query?.derived).toEqual([
      { name: 's', expr: 'falls(gmv, 2)' },
    ])
    const eq = widgetToForm(
      widget('w3', {
        query: q({ filters: { and: [{ field: 'area', op: 'eq', value: '华东' }] } }),
      }),
    )
    expect(eq.conditions).toEqual([{ dimension: 'area', values: ['华东'] }])
    const textForm = widgetToForm({ ...widget('t'), kind: 'text', query: undefined, text: '说明' })
    expect(textForm.text).toBe('说明')
  })
})

describe('rendering', () => {
  const cols = {
    area: { name: 'area', role: 'dimension', ref: 'dim:area', label: '大区' },
    channel: { name: 'channel', role: 'dimension', ref: 'dim:channel', label: '渠道' },
    period: { name: 'period', role: 'time', ref: 'time:week', label: '周' },
    gmv: { name: 'gmv', role: 'metric', ref: 'metric:gmv', label: 'GMV', caliber: 'gmv@v1' },
    share: {
      name: 'gmv_share',
      role: 'derived',
      ref: 'expr:share(gmv)',
      label: 'GMV占比',
      format: 'percent',
    },
    daily: { name: 'gmv_daily', role: 'derived', ref: 'expr:daily(gmv)', label: '日均GMV' },
    wow: {
      name: 'gmv_wow',
      role: 'compare',
      ref: 'metric:gmv',
      label: 'GMV 周环比',
      format: 'percent',
    },
  }
  it('chooses chart axes', () => {
    const bar = result([cols.area, cols.channel, cols.gmv], [])
    expect(chartFor(widget('w'), bar)).toEqual({
      type: 'bar',
      x: 'area',
      y: ['gmv'],
      series: 'channel',
      percent: false,
    })
    const line = result([cols.channel, cols.period, cols.gmv], [])
    expect(chartFor(widget('w', { kind: 'line' }), line)).toMatchObject({
      x: 'period',
      series: 'channel',
    })
    expect(chartFor(widget('w', { kind: 'line' }), result([cols.gmv], []))).toBeNull()
    const shares = result([cols.channel, cols.gmv, cols.share], [])
    expect(chartFor(widget('w'), shares)).toMatchObject({ y: ['gmv_share'], percent: true })
    const ratio = { ...cols.share, name: 'metric_ratio', ref: 'expr:ratio(refund, gmv)' }
    expect(chartFor(widget('w'), result([cols.channel, cols.gmv, ratio], []))).toMatchObject({
      y: ['metric_ratio'],
      percent: true,
    })
    expect(chartFor(widget('w'), result([cols.gmv], []))).toBeNull()
    expect(chartFor(widget('w', { kind: 'table' }), bar)).toBeNull()
  })

  it('reads dimensions and KPI figures', () => {
    expect(dimensionOf(cols.area)).toBe('area')
    expect(dimensionOf(cols.gmv)).toBeNull()
    expect(dimensionOf(undefined)).toBeNull()
    const k = kpiFigures(result([cols.gmv, cols.wow], [{ gmv: 100, gmv_wow: -0.1 }]))
    expect(k).toMatchObject({ value: 100, change: -0.1 })
    expect(
      kpiFigures(result([cols.gmv, cols.daily], [{ gmv: 700, gmv_daily: 100 }])),
    ).toMatchObject({ value: 100, metric: cols.daily })
    const ratio = { ...cols.share, name: 'metric_ratio', ref: 'expr:ratio(refund, gmv)' }
    const own = { ...cols.wow, name: 'metric_ratio_wow_diff', ref: ratio.ref }
    expect(
      kpiFigures(
        result(
          [cols.gmv, ratio, cols.wow, own],
          [{ gmv: 100, metric_ratio: 0.2, gmv_wow: -0.1, metric_ratio_wow_diff: 0.01 }],
        ),
      ),
    ).toMatchObject({ value: 0.2, change: 0.01, changeColumn: own })
    expect(kpiFigures(result([], []))).toEqual({
      value: null,
      metric: null,
      change: null,
      changeColumn: null,
    })
  })

  it('writes follow-up questions and times', () => {
    const w = widget('w', { title: 'GMV' })
    expect(
      followUpQuestion(w, {
        time: { relative: 'last_week' },
        dimensions: { area: ['华东'] },
        linkage: {},
      }),
    ).toBe('为什么上周华东GMV变化了？')
    expect(
      followUpQuestion({ ...w, title: '', followTime: false }, { dimensions: {}, linkage: {} }),
    ).toBe('为什么上周这个指标变化了？')
    expect(
      followUpQuestion(
        { ...w, query: undefined, followTime: false },
        { dimensions: {}, linkage: {} },
      ),
    ).toBe('为什么GMV变化了？')
    expect(clock(new Date(2026, 11, 16, 9, 5))).toBe('09:05')
  })

  it('shows the published version to viewers', () => {
    const v = { draft: spec, published: null } as unknown as DashboardView
    expect(visibleSpec(v)).toBe(spec)
    expect(visibleSpec({ ...v, published: { ...spec, title: '已发布' } })?.title).toBe('已发布')
    expect(visibleSpec({ ...v, draft: null })).toBeNull()
  })
})

describe('calculated fields from an analysis', () => {
  const calculations = [{ label: '占比', metric: 'gmv', op: 'share', by: [] }]
  const query = q({
    dimensions: [{ dimension: 'area' }],
    order_by: [{ field: 'area', desc: false }],
    limit: 1000,
  })

  it('goes to a line or bar chart when the chart can draw it', () => {
    const daily = q({
      dimensions: [],
      time: { grain: 'day' },
      order_by: [{ field: 'period', desc: false }],
    })
    const running = [{ label: '累计', metric: 'gmv', op: 'running', by: [] }]
    const spec = { type: 'line', x: 'period', y: ['gmv'], series: null, percent: false }
    const w = widgetFromAnswer(daily, spec, '', running)
    expect(w).toMatchObject({ kind: 'line', calculations: running })
    const r = result(
      [
        { name: 'period', role: 'time', label: '时间' },
        { name: 'gmv', role: 'metric', label: 'GMV' },
        { name: 'calc_2', role: 'derived', label: '累计', ref: 'analysis:running' },
      ],
      [{ period: '2026-12-14', gmv: 1, calc_2: 1 }],
    )
    expect(chartView(w, r)?.spec.y).toEqual(['calc_2'])
    // 按指标排序时，累计的先后不是时间先后。
    const bySize = { ...daily, order_by: [{ field: 'gmv', desc: true }] }
    expect(widgetFromAnswer(bySize, spec, '', running).kind).toBe('table')

    const rank = [{ label: '排名', metric: 'gmv', op: 'rank', by: [] }]
    const bar = { ...spec, type: 'bar', x: 'area' }
    const ranked = widgetFromAnswer(query, bar, '', rank)
    expect(ranked.kind).toBe('bar')
    const areas = result(
      [
        { name: 'area', role: 'dimension', label: '大区', ref: 'dim:area' },
        { name: 'gmv', role: 'metric', label: 'GMV' },
        { name: 'calc_2', role: 'derived', label: '排名', ref: 'analysis:rank' },
      ],
      [{ area: '华东', gmv: 1, calc_2: 1 }],
    )
    expect(chartView(ranked, areas)?.spec).toMatchObject({ type: 'hbar', rank: 'calc_2' })
    expect(calculationProblem('kpi', rank, query)).toContain('指标卡')
    expect(calculationProblem('table', rank, query)).toBeNull()
  })

  it('lands in a table otherwise and keeps the fields', () => {
    const w = widgetFromAnswer(
      query,
      { type: 'bar', x: 'area', y: ['gmv'], series: null, percent: false },
      '占比',
      calculations,
    )
    expect(w.kind).toBe('table')
    expect(w.calculations).toEqual(calculations)
    expect(widgetFromAnswer(query, undefined, '', [])).not.toHaveProperty('calculations')
  })

  it('edits only the presentation, never the query behind the fields', () => {
    const w = widget('w1', { kind: 'table', query, calculations })
    const form = widgetToForm(w)
    expect(formError(form)).toBeNull()
    expect(formToWidget(form, 'w1')).toEqual(w)
    const renamed = formToWidget({ ...form, title: '新标题', followTime: false }, 'w1')
    expect(renamed).toEqual({ ...w, title: '新标题', followTime: false })
    expect(formError({ ...form, kind: 'bar' })).toContain('不分组的降序排名')
    expect(widgetToForm(widget('w2')).source).toBeUndefined()
    expect(copyWidget([w], 0)[1]?.calculations).toEqual(calculations)
  })
})

describe('crosstabs', () => {
  const query = q({
    dimensions: [{ dimension: 'area' }, { dimension: 'channel' }],
    order_by: [{ field: 'area', desc: false }],
    limit: 1000,
  })
  const pivot = { column: 'area', total: true, flipped: true }

  it('comes from an analysis with its column, totals and orientation', () => {
    const w = widgetFromAnswer(query, undefined, '', [], pivot)
    expect(w).toMatchObject({ kind: 'pivot', pivot })
    expect(widgetFromAnswer(query, undefined, '')).not.toHaveProperty('pivot')
    const calculations = [{ label: '占比', metric: 'gmv', op: 'share', by: [] }]
    expect(widgetFromAnswer(query, undefined, '', calculations, pivot).kind).toBe('pivot')
  })

  it('goes through the form unchanged and lets the layout be edited', () => {
    const w = widget('w1', { kind: 'pivot', query, pivot })
    const form = widgetToForm(w)
    expect(formError(form)).toBeNull()
    expect(formToWidget(form, 'w1')).toEqual(w)
    const edited = formToWidget({ ...form, pivotColumn: 'channel', pivotTotal: false }, 'w1')
    expect(edited.pivot).toEqual({ column: 'channel', total: false, flipped: true })
    expect(formToWidget({ ...form, kind: 'table', limit: '' }, 'w1')).not.toHaveProperty('pivot')
    const calculations = [{ label: '占比', metric: 'gmv', op: 'share', by: [] }]
    const source = widgetToForm(widget('w1', { kind: 'pivot', query, pivot, calculations }))
    expect(formError(source)).toBeNull()
    expect(formToWidget({ ...source, pivotFlipped: false }, 'w1').pivot?.flipped).toBe(false)
  })

  it('spreads the last dimension when none is picked and checks the shape', () => {
    const form = { ...emptyForm('pivot'), metrics: ['gmv'] }
    expect(formError(form)).toContain('交叉表需要')
    const two = { ...form, dimensions: ['area', 'channel'] }
    expect(pivotColumnOf(two)).toBe('channel')
    expect(formToWidget(two, 'w1').query?.order_by).toEqual([{ field: 'gmv', desc: true }])
    expect(formToWidget({ ...two, grain: 'week' }, 'w1').query?.order_by).toEqual([
      { field: 'period', desc: false },
    ])
    const having = { field: 'gmv', op: 'gt', value: 1 }
    expect(formError({ ...two, keep: { having } })).toContain('显示小计和合计')
    expect(formError({ ...two, keep: { having }, pivotTotal: false })).toBeNull()
  })
})

describe('row limits', () => {
  const rows = Array.from({ length: 200 }, (_, i) => ({ area: `a${i}` }))
  const cut = { ...result([], rows), truncated: true }

  it('says how many rows a truncated widget shows', () => {
    expect(rowLimitNote(widget('w', { kind: 'table' }), cut)).toBe(
      '只显示前 200 行，缩小筛选范围可查看其余数据',
    )
    expect(rowLimitNote(widget('w', { kind: 'line' }), cut)).toBe(
      '只显示前 200 行，部分日期可能未显示，请缩短时间范围或减少拆分',
    )
    expect(rowLimitNote(widget('w', { kind: 'bar' }), cut)).toBe('只显示前 200 行')
    const pivot = { column: 'area', total: true, flipped: false }
    const cross = widget('w', { kind: 'pivot', pivot })
    expect(rowLimitNote(cross, cut)).toBe('只显示前 200 个分组')
    expect(rowLimitNote(cross, cut, true)).toBe('只显示前 200 个分组，小计和合计仍按全部数据计算')
    const calculations = [{ label: '占比', metric: 'gmv', op: 'share', by: [] }]
    expect(rowLimitNote(widget('w', { kind: 'table', calculations }), cut)).toBe('只显示前 200 行')
  })

  it('stays silent when nothing is missing', () => {
    expect(rowLimitNote(widget('w', { kind: 'table' }), result([], rows))).toBeNull()
    expect(rowLimitNote(widget('w', { kind: 'kpi' }), cut)).toBeNull()
  })
})

describe('version history', () => {
  const summary = (number: number, current = false) => ({ number, current }) as VersionSummary
  const from = (problems: string[]) => ({ number: 2, problems }) as unknown as VersionView

  it('opens with the version before the current one', () => {
    expect(firstToPreview([summary(3, true), summary(2), summary(1)])).toBe(2)
    expect(firstToPreview([summary(1, true)])).toBe(1)
    expect(firstToPreview([])).toBeNull()
  })

  it('says that restoring did not publish, and what to repair first', () => {
    expect(restoredNotice(from([]))).toEqual({
      ok: true,
      text: '已把第 2 版写入草稿，其他人看到的内容没有变化。核对后点击「发布」生效。',
    })
    const broken = restoredNotice(
      from(['组件「订单」：指标「订单数」已下线', '筛选器「x」：维度已不存在']),
    )
    expect(broken.ok).toBe(false)
    expect(broken.text).toContain(
      '请先处理以下内容再发布：组件「订单」：指标「订单数」已下线；筛选器「x」：维度已不存在',
    )
  })
})
