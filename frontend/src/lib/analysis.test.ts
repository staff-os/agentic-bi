import { describe, expect, it } from 'vitest'
import {
  addMetric,
  addRow,
  blankLayout,
  byDomain,
  chartProblem,
  chartSpec,
  dimensionName,
  drill,
  effectiveChart,
  exclude,
  incompatibleReason,
  keepOnly,
  layoutProblem,
  metricName,
  panelFields,
  pickActions,
  pivot,
  pivotRows,
  rangeKey,
  rangeLabel,
  recommend,
  remember,
  removeDimension,
  removeMetric,
  setColumn,
  setTime,
  summary,
  widgetChart,
  describeCalculation,
  withShares,
  type AnalysisLayout,
  type FieldPanel,
} from './analysis'
import { chartView, widgetFromAnswer } from './dashboard'
import type { QueryResult } from './types'

const fields: FieldPanel = {
  datasets: [
    { key: 'ds_trade', name: '交易渠道日汇总', domain: 'trade' },
    { key: 'ds_inventory', name: '库存日快照', domain: 'supply' },
  ],
  metrics: [
    {
      key: 'gmv',
      name: 'GMV',
      domain: 'trade',
      domainName: '交易',
      type: 'atomic',
      unit: 'CNY',
      format: 'currency',
      additive: true,
      description: '',
      datasets: ['ds_trade'],
    },
    {
      key: 'pay_cvr',
      name: '支付转化率',
      domain: 'trade',
      domainName: '交易',
      type: 'atomic',
      unit: '%',
      format: 'percent',
      additive: false,
      description: '',
      datasets: ['ds_trade'],
    },
    {
      key: 'stock_qty',
      name: '期末库存',
      domain: 'supply',
      domainName: '供应链',
      type: 'atomic',
      unit: '件',
      format: 'number',
      additive: true,
      description: '',
      datasets: ['ds_inventory', 'ds_unknown'],
    },
  ],
  dimensions: [
    {
      key: 'area',
      name: '大区',
      domain: 'trade',
      parent: null,
      child: 'province',
      datasets: ['ds_trade', 'ds_inventory'],
    },
    {
      key: 'province',
      name: '省份',
      domain: 'trade',
      parent: 'area',
      child: null,
      datasets: ['ds_trade'],
    },
    {
      key: 'channel',
      name: '渠道',
      domain: 'trade',
      parent: null,
      child: null,
      datasets: ['ds_trade'],
    },
  ],
  grains: ['day', 'week', 'month'],
}

const layout = (patch: Partial<AnalysisLayout> = {}): AnalysisLayout => ({
  ...blankLayout(),
  metrics: ['gmv'],
  ...patch,
})

const result = (rows: Record<string, unknown>[], total?: Record<string, unknown>): QueryResult => ({
  status: 'ok',
  columns: [
    { name: 'area', role: 'dimension', ref: 'dim:area', label: '大区' },
    { name: 'channel', role: 'dimension', ref: 'dim:channel', label: '渠道' },
    { name: 'gmv', role: 'metric', ref: 'metric:gmv', label: 'GMV', unit: 'CNY' },
    { name: 'pay_cvr', role: 'metric', ref: 'metric:pay_cvr', label: '支付转化率' },
  ],
  rows,
  total: total ?? null,
  rowCount: rows.length,
  truncated: false,
  resultId: 'r1',
  warnings: [],
  lineage: { calibers: ['gmv@v2'], datasets: ['ds_trade'], unverified: false },
})

describe('ranges and names', () => {
  it('names preset and custom ranges', () => {
    expect(blankLayout().time.range).toBeNull()
    expect(rangeKey(null)).toBe('auto')
    expect(rangeLabel(undefined)).toBe('按业务自动')
    expect(rangeKey({ relative: 'last_n_days', n: 30 })).toBe('last_30')
    expect(rangeKey({ relative: 'last_n_weeks', n: 12 })).toBe('original')
    expect(rangeLabel({ relative: 'last_n_weeks', n: 12 })).toBe('近 12 周')
    expect(rangeLabel({ relative: 'all_records' })).toBe('全部记录（按当前状态）')
    expect(rangeKey({ relative: 'last_n_weeks', n: 8 })).toBe('last_8w')
    expect(rangeKey({ relative: 'last_year' })).toBe('last_year')
    expect(rangeKey({ start: '2026-01-01', end: '2026-02-01' })).toBe('custom')
    expect(rangeLabel({ relative: 'last_week' })).toBe('上周')
    expect(rangeLabel({ start: '2026-01-01', end: '2026-02-01' })).toBe('2026-01-01 至 2026-02-01')
    expect(rangeLabel({ start: '2026-01-01' })).toBe('2026-01-01 至 ?')
    expect(rangeLabel({ relative: 'odd' })).toBe('odd')
    expect(metricName(fields, 'gmv')).toBe('GMV')
    expect(metricName(fields, 'nope')).toBe('nope')
    expect(dimensionName(fields, 'area')).toBe('大区')
    expect(dimensionName(fields, 'nope')).toBe('nope')
  })
})

describe('the field panel', () => {
  it('says which dimensions do not fit the chosen metrics', () => {
    expect(incompatibleReason(fields, ['gmv'], 'channel')).toBeNull()
    expect(incompatibleReason(fields, ['stock_qty'], 'channel')).toBe(
      '「期末库存」的数据集「库存日快照」没有「渠道」',
    )
    expect(incompatibleReason(fields, ['gmv', 'stock_qty'], 'area')).toBe(
      '「期末库存」的数据集「ds_unknown」没有「大区」',
    )
    expect(incompatibleReason(fields, ['nope'], 'area')).toBeNull()
    expect(incompatibleReason(fields, ['gmv'], 'nope')).toBeNull()
  })

  it('narrows to a dataset and a search and groups by domain', () => {
    const all = panelFields(fields, null, '')
    expect(all.metrics).toHaveLength(3)
    const inv = panelFields(fields, 'ds_inventory', '')
    expect(inv.metrics.map((m) => m.key)).toEqual(['stock_qty'])
    expect(inv.dimensions.map((d) => d.key)).toEqual(['area'])
    expect(panelFields(fields, null, 'gm').metrics.map((m) => m.key)).toEqual(['gmv'])
    expect(panelFields(fields, null, '省').dimensions.map((d) => d.key)).toEqual(['province'])
    expect(byDomain(fields.metrics).map(([d, ms]) => [d, ms.length])).toEqual([
      ['交易', 2],
      ['供应链', 1],
    ])
  })
})

describe('editing the layout', () => {
  it('adds and removes metrics with what depends on them', () => {
    const l = layout({
      conditions: [{ metric: 'gmv', op: 'gt', values: [1] }],
      sort: { by: 'gmv', desc: true },
    })
    expect(addMetric(l, 'gmv')).toBe(l)
    expect(addMetric(l, 'pay_cvr').metrics).toEqual(['gmv', 'pay_cvr'])
    const full = layout({ metrics: Array.from({ length: 10 }, (_, i) => `m${i}`) })
    expect(addMetric(full, 'x')).toBe(full)
    const removed = removeMetric(l, 'gmv')
    expect(removed.metrics).toEqual([])
    expect(removed.conditions).toEqual([])
    expect(removed.sort).toBeNull()
    expect(removeMetric(addMetric(l, 'pay_cvr'), 'pay_cvr').sort).toEqual({ by: 'gmv', desc: true })
  })

  it('moves dimensions between rows and the column', () => {
    let l = addRow(layout(), 'area')
    expect(addRow(l, 'area')).toBe(l)
    l = setColumn(l, 'area')
    expect(l.rows).toEqual([])
    expect(l.column).toBe('area')
    l = addRow(l, 'area')
    expect(l.column).toBeNull()
    const three = layout({ rows: ['a', 'b', 'c'] })
    expect(addRow(three, 'd')).toBe(three)
    const keep = addRow(layout({ column: 'channel' }), 'area')
    expect(keep.column).toBe('channel')
    const sorted = layout({ rows: ['area'], column: 'channel', sort: { by: 'area', desc: false } })
    expect(removeDimension(sorted, 'area')).toMatchObject({
      rows: [],
      column: 'channel',
      sort: null,
    })
    expect(removeDimension(sorted, 'channel')).toMatchObject({ rows: ['area'], column: null })
  })

  it('keeps a grain and a comparison apart', () => {
    const l = layout({ sort: { by: 'period', desc: false } })
    const weekly = setTime(l, { grain: 'week' })
    expect(weekly.time.grain).toBe('week')
    expect(weekly.sort).toEqual({ by: 'period', desc: false })
    const compared = setTime(weekly, { compare: 'yoy' })
    expect(compared.time).toMatchObject({ grain: null, compare: 'yoy' })
    expect(compared.sort).toBeNull()
    expect(setTime(compared, { grain: 'day' }).time.compare).toBeNull()
    expect(setTime(l, { range: { relative: 'last_week' } }).time.range).toEqual({
      relative: 'last_week',
    })
  })

  it('keeps only, excludes and drills on clicked values', () => {
    const l = layout({
      rows: ['area'],
      filters: [{ dimension: 'area', op: 'not_in', values: ['华北'] }],
      sort: { by: 'area', desc: true },
    })
    expect(keepOnly(l, 'area', '华东').filters).toEqual([
      { dimension: 'area', op: 'in', values: ['华东'] },
    ])
    expect(exclude(l, 'area', '华南').filters).toEqual([
      { dimension: 'area', op: 'not_in', values: ['华北', '华南'] },
    ])
    expect(exclude(layout(), 'channel', '直播').filters).toEqual([
      { dimension: 'channel', op: 'not_in', values: ['直播'] },
    ])
    const down = drill(l, 'area', '华东', 'province')
    expect(down.rows).toEqual(['province'])
    expect(down.filters).toEqual([{ dimension: 'area', op: 'in', values: ['华东'] }])
    expect(down.sort).toBeNull()
    const asColumn = drill(
      layout({ column: 'area', sort: { by: 'gmv', desc: true } }),
      'area',
      '华东',
      'province',
    )
    expect(asColumn.column).toBe('province')
    expect(asColumn.sort).toEqual({ by: 'gmv', desc: true })
  })

  it('remembers at most twenty steps', () => {
    let stack: AnalysisLayout[] = []
    for (let i = 0; i < 25; i++) stack = remember(stack, layout({ limit: i }))
    expect(stack).toHaveLength(20)
    expect(stack[0]?.limit).toBe(5)
  })

  it('says what blocks running', () => {
    expect(layoutProblem(fields, blankLayout())).toBe('请至少选择一个指标')
    expect(layoutProblem(fields, layout({ metrics: ['stock_qty'], rows: ['channel'] }))).toContain(
      '没有「渠道」',
    )
    expect(layoutProblem(fields, layout({ metrics: ['stock_qty'], column: 'channel' }))).toContain(
      '没有「渠道」',
    )
    expect(
      layoutProblem(fields, layout({ filters: [{ dimension: 'area', op: 'in', values: [' '] }] })),
    ).toBe('「大区」的筛选还没有选取值')
    expect(
      layoutProblem(
        fields,
        layout({ conditions: [{ metric: 'gmv', op: 'between', values: [1] }] }),
      ),
    ).toBe('「GMV」的条件需要 2 个数值')
    expect(
      layoutProblem(
        fields,
        layout({ conditions: [{ metric: 'gmv', op: 'gt', values: [Number.NaN] }] }),
      ),
    ).toBe('「GMV」的条件需要 1 个数值')
    const dates = (start?: string, end?: string) => layout({ time: { range: { start, end } } })
    expect(layoutProblem(fields, dates('2026-01-01'))).toBe('请填写开始和结束日期')
    expect(layoutProblem(fields, dates('2026-02-01', '2026-01-01'))).toBe(
      '结束日期不能早于开始日期',
    )
    expect(layoutProblem(fields, dates('2026-01-01', '2026-02-01'))).toBeNull()
    expect(layoutProblem(fields, layout({ time: { range: null } }))).toBeNull()
  })

  it('summarizes a layout in one line', () => {
    const l = layout({
      metrics: ['gmv', 'pay_cvr'],
      rows: ['area'],
      column: 'channel',
      time: { grain: 'week', range: { relative: 'last_n_weeks', n: 8 } },
      filters: [{ dimension: 'channel', op: 'in', values: ['直播'] }],
    })
    expect(summary(fields, l)).toBe('GMV、支付转化率 · 按 周、大区、渠道 · 近 8 周 · 筛选 1 条')
    expect(
      summary(null, layout({ time: { compare: 'yoy', range: { relative: 'last_week' } } })),
    ).toBe('gmv · 上周 · 同比')
    expect(summary(null, blankLayout())).toBe('（未选指标） · 按业务自动')
    expect(summary(null, layout({ time: { range: { relative: 'last_n_days', n: 30 } } }))).toBe(
      'gmv · 近 30 天',
    )
    expect(summary(null, layout({ time: { grain: 'hour', compare: 'qoq' } }))).toBe(
      'gmv · 按 hour · 按业务自动 · qoq',
    )
  })
})

describe('charts', () => {
  const rows3 = result([
    { area: '华东', gmv: 3 },
    { area: '华南', gmv: 2 },
    { area: '华北', gmv: 1 },
  ])

  it('checks each chart against the layout', () => {
    expect(chartProblem('kpi', layout(), null, fields)).toBeNull()
    expect(chartProblem('kpi', layout({ rows: ['area'] }), null, fields)).toContain('不能有维度')
    expect(
      chartProblem('kpi', layout({ metrics: ['a', 'b', 'c', 'd', 'e'] }), null, fields),
    ).toContain('最多显示 4')
    const weekly = { grain: 'week' }
    expect(chartProblem('line', layout(), null, fields)).toContain('需要按时间拆分')
    expect(
      chartProblem(
        'line',
        layout({ time: weekly, rows: ['area'], column: 'channel' }),
        null,
        fields,
      ),
    ).toContain('1 个维度')
    expect(
      chartProblem(
        'line',
        layout({ time: weekly, metrics: ['a', 'b', 'c', 'd', 'e'] }),
        null,
        fields,
      ),
    ).toContain('4 个指标')
    expect(chartProblem('line', layout({ time: weekly, rows: ['area'] }), null, fields)).toBeNull()
    expect(chartProblem('bar', layout(), null, fields)).toBe('柱状图需要 1 个行维度或按时间拆分')
    expect(
      chartProblem(
        'hbar',
        layout({ rows: ['area'], metrics: ['a', 'b', 'c', 'd', 'e'] }),
        null,
        fields,
      ),
    ).toBe('条形图最多 4 个指标')
    expect(
      chartProblem(
        'bar',
        layout({ rows: ['area'], column: 'channel', metrics: ['gmv', 'pay_cvr'] }),
        null,
        fields,
      ),
    ).toContain('只能显示 1 个指标')
    expect(chartProblem('bar', layout({ rows: ['area'] }), null, fields)).toBeNull()
    expect(chartProblem('stacked', layout({ rows: ['area'] }), null, fields)).toContain('列维度')
    expect(
      chartProblem(
        'stacked',
        layout({ rows: ['area'], column: 'channel', metrics: ['pay_cvr'] }),
        null,
        fields,
      ),
    ).toContain('可加')
    expect(
      chartProblem('stacked', layout({ rows: ['area'], column: 'channel' }), null, fields),
    ).toBeNull()
    expect(chartProblem('pie', layout({ rows: ['area', 'channel'] }), null, fields)).toContain(
      '正好 1 个',
    )
    expect(
      chartProblem('pie', layout({ rows: ['area'], metrics: ['pay_cvr'] }), null, fields),
    ).toContain('可加')
    const many = result(Array.from({ length: 13 }, (_, i) => ({ area: `a${i}`, gmv: 1 })))
    expect(chartProblem('pie', layout({ rows: ['area'] }), many, fields)).toBe(
      '饼图最多 12 行，当前 13 行',
    )
    expect(
      chartProblem('pie', layout({ rows: ['area'] }), result([{ area: 'x', gmv: -1 }]), fields),
    ).toBe('饼图不能有负值')
    expect(chartProblem('pie', layout({ rows: ['area'] }), rows3, fields)).toBeNull()
    expect(chartProblem('pivot', layout(), null, fields)).toBe('交叉表需要列维度')
    expect(chartProblem('pivot', layout({ column: 'channel' }), null, fields)).toBeNull()
    expect(chartProblem('table', layout(), null, fields)).toBeNull()
  })

  it('recommends a chart from the shape of the layout', () => {
    expect(recommend(layout(), null, fields)).toBe('kpi')
    expect(recommend(layout({ metrics: ['a', 'b', 'c', 'd', 'e'] }), null, fields)).toBe('table')
    expect(recommend(layout({ time: { grain: 'week' } }), null, fields)).toBe('line')
    expect(recommend(layout({ rows: ['area'], column: 'channel' }), null, fields)).toBe('stacked')
    expect(
      recommend(layout({ rows: ['area'], column: 'channel', metrics: ['pay_cvr'] }), null, fields),
    ).toBe('pivot')
    expect(recommend(layout({ rows: ['area'] }), rows3, fields)).toBe('bar')
    const many = result(Array.from({ length: 21 }, (_, i) => ({ area: `a${i}`, gmv: 1 })))
    expect(recommend(layout({ rows: ['area'] }), many, fields)).toBe('hbar')
    expect(recommend(layout({ rows: ['area', 'channel'] }), null, fields)).toBe('table')
  })

  it('falls back to the table when the chosen chart does not fit', () => {
    expect(effectiveChart(layout({ rows: ['area'] }), rows3, fields)).toEqual({
      kind: 'bar',
      problem: null,
    })
    expect(effectiveChart(layout({ chart: 'line' }), null, fields)).toEqual({
      kind: 'table',
      problem: '折线图需要按时间拆分（选择时间粒度）',
    })
    expect(effectiveChart(layout({ chart: 'pie', rows: ['area'] }), rows3, fields)).toEqual({
      kind: 'pie',
      problem: null,
    })
  })

  it.each([{ rows: ['area'] }, { column: 'area' }])('分组折线转看板时保留全部指标 %o', (group) => {
    const metrics = ['gmv', 'order_cnt']
    const l = layout({ ...group, time: { grain: 'day' }, metrics })
    const r = result([])
    r.columns = [
      { name: 'period', role: 'time', label: '日期' },
      { name: 'area', role: 'dimension', label: '地区' },
      { name: 'gmv', role: 'metric', label: '金额' },
      { name: 'order_cnt', role: 'metric', label: '数量' },
    ]
    expect(recommend(l, r, fields)).toBe('line')
    const expected = { type: 'line', x: 'period', series: 'area', y: metrics, percent: false }
    expect(chartSpec('line', l)).toEqual(expected)
    const { spec } = widgetChart('line', l)
    expect(spec).toEqual(expected)
    const widget = widgetFromAnswer(
      {
        version: 'semq/v1',
        metrics: metrics.map((metric) => ({ metric })),
        dimensions: [{ dimension: 'area' }],
        time: { grain: 'day' },
      },
      spec,
      '地区趋势',
    )
    expect(chartView(widget, r)?.spec).toEqual(expected)
  })

  it('builds the chart spec and the dashboard widget chart', () => {
    expect(chartSpec('bar', layout({ rows: ['area'], metrics: ['gmv', 'pay_cvr'] }))).toEqual({
      type: 'bar',
      x: 'area',
      y: ['gmv', 'pay_cvr'],
      series: null,
      percent: false,
    })
    expect(chartSpec('line', layout({ time: { grain: 'week' }, rows: ['area'] }))).toMatchObject({
      x: 'period',
      series: 'area',
      y: ['gmv'],
    })
    expect(
      chartSpec('stacked', layout({ rows: ['area'], column: 'channel', metrics: ['gmv'] })).series,
    ).toBe('channel')
    expect(chartSpec('pie', layout({ metrics: ['gmv', 'pay_cvr'] }))).toMatchObject({
      x: null,
      y: ['gmv'],
    })
    expect(widgetChart('bar', layout({ rows: ['area'] }))).toMatchObject({
      spec: { type: 'bar' },
      note: null,
    })
    expect(widgetChart('pie', layout({ rows: ['area'] })).note).toBe(
      '看板暂不支持饼图，将以柱状图显示',
    )
    expect(widgetChart('pivot', layout({ column: 'channel' }))).toMatchObject({
      spec: { type: 'pivot' },
      note: null,
    })
    expect(widgetChart('hbar', layout()).spec.type).toBe('bar')
    expect(widgetChart('stacked', layout()).spec.type).toBe('bar')
    expect(widgetChart('kpi', layout()).note).toBeNull()
    expect(widgetChart('line', layout()).note).toBeNull()
    expect(widgetChart('table', layout()).note).toBeNull()
    const share = { label: '占比', metric: 'gmv', op: 'share', by: ['area', 'period'] }
    const calculated = widgetChart('bar', layout({ rows: ['area'], calculations: [share] }))
    expect(calculated.spec.type).toBe('table')
    expect(calculated.note).toContain('以表格显示')
    const running = { label: '累计', metric: 'gmv', op: 'running', by: [] }
    const daily = layout({ time: { grain: 'day' }, calculations: [running] })
    expect(widgetChart('line', daily)).toMatchObject({ spec: { type: 'line' }, note: null })
    expect(widgetChart('line', { ...daily, sort: { by: 'gmv', desc: true } }).spec.type).toBe(
      'table',
    )
    const rank = layout({ rows: ['area'], calculations: [{ ...running, op: 'rank' }] })
    expect(widgetChart('hbar', rank)).toMatchObject({ spec: { type: 'bar' }, note: null })
    expect(recommend(rank, null, fields)).toBe('hbar')
    const name = (k: string) => (k === 'gmv' ? 'GMV' : '大区')
    expect(describeCalculation(share, name)).toBe('GMV · 组内占比 · 大区 / 时间')
    expect(describeCalculation({ ...share, op: 'other', by: [] }, name)).toBe('GMV · other · 全部')
  })
})

describe('tables', () => {
  it('占比区分空值、缺少字段和真实的零', () => {
    const r = result([{ gmv: null }, {}, { gmv: 0 }, { gmv: 12 }], { gmv: 12 })
    const out = withShares(r, layout({ total: true }), fields)
    expect(out.rows.map((row) => row.gmv__share)).toEqual([null, null, 0, 1])
  })

  it('adds a share of total after each additive metric', () => {
    const l = layout({ metrics: ['gmv', 'pay_cvr'], rows: ['area'], total: true })
    const r = result(
      [
        { area: '华东', gmv: 30, pay_cvr: 0.1 },
        { area: '华南', gmv: 10, pay_cvr: 0.2 },
      ],
      { area: null, gmv: 40, pay_cvr: 0.15 },
    )
    const out = withShares(r, l, fields)
    expect(out.columns.map((c) => c.name)).toEqual([
      'area',
      'channel',
      'gmv',
      'gmv__share',
      'pay_cvr',
    ])
    expect(out.rows.map((x) => x.gmv__share)).toEqual([0.75, 0.25])
    expect(out.total?.gmv__share).toBe(1)
    const zero = withShares(result([{ gmv: 1 }], { gmv: 0 }), l, fields)
    expect(zero.rows[0]?.gmv__share).toBeNull()
    const plain = result([{ gmv: 1 }])
    expect(withShares(plain, l, fields)).toBe(plain)
  })

  it('spreads a long result across the column dimension', () => {
    const l = layout({ metrics: ['gmv'], rows: ['area'], column: 'channel' })
    const r = result([
      { area: '华东', channel: '直播', gmv: 1 },
      { area: '华东', channel: '搜索', gmv: 2 },
      { area: '华南', channel: '搜索', gmv: 3 },
    ])
    const p = pivot(r, pivotRows(l), 'channel')
    expect(p.keys.map((k) => k.name)).toEqual(['area'])
    expect(p.values).toEqual(['直播', '搜索'])
    expect(p.metrics.map((m) => m.name)).toEqual(['gmv', 'pay_cvr'])
    expect(p.lines).toEqual([
      {
        key: ['华东'],
        cells: [
          [1, null],
          [2, null],
        ],
      },
      {
        key: ['华南'],
        cells: [
          [null, null],
          [3, null],
        ],
      },
    ])
    expect(p.cut).toBe(false)
    expect(p.clash).toBe(false)
    // 脱敏后两个渠道都显示为 **，同一格会互相覆盖。
    const masked = result([
      { area: '华东', channel: '**', gmv: 1 },
      { area: '华东', channel: '**', gmv: 2 },
    ])
    expect(pivot(masked, ['area'], 'channel').clash).toBe(true)
    expect(pivotRows(layout({ rows: ['area'], time: { grain: 'week' } }))).toEqual([
      'area',
      'period',
    ])
    const wide = result(
      Array.from({ length: 51 }, (_, i) => ({ area: 'a', channel: `c${i}`, gmv: i })),
    )
    const cut = pivot(wide, ['period'], 'channel')
    expect(cut.values).toHaveLength(50)
    expect(cut.cut).toBe(true)
    expect(cut.keys).toEqual([])
  })
})

describe('clicking a value', () => {
  it('offers only, exclude and drill', () => {
    const actions = pickActions(fields, 'area', '华东')
    expect(actions.map((a) => a.label)).toEqual(['只看「华东」', '排除「华东」', '下钻到 省份'])
    const l = layout({ rows: ['area'] })
    expect(actions[0]?.apply(l).filters[0]).toEqual({
      dimension: 'area',
      op: 'in',
      values: ['华东'],
    })
    expect(actions[1]?.apply(l).filters[0]?.op).toBe('not_in')
    expect(actions[2]?.apply(l).rows).toEqual(['province'])
    expect(pickActions(fields, 'channel', '直播')).toHaveLength(2)
    expect(pickActions(fields, 'period', '2026-12-07')).toEqual([])
  })
})
