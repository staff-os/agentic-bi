import { describe, expect, it } from 'vitest'
import type { Calculation } from './analysis'
import { chartRows, MAX_RANKED, rankLabel, withCalculations } from './calculationCharts'
import type { ChartSpec, QueryResult } from './types'

const calc = (label: string, op: string, by: string[] = [], metric = 'gmv'): Calculation => ({
  label,
  metric,
  op,
  by,
})

/** A result with one column per calculated field, named as the server names them. */
function result(calculations: Calculation[], rows: Record<string, unknown>[] = []): QueryResult {
  return {
    columns: [
      { name: 'gmv', role: 'metric', label: 'GMV', ref: 'metric:gmv' },
      ...calculations.map((c, i) => ({
        name: `calc_${i + 2}`,
        role: 'derived',
        label: c.label,
        ref: `analysis:${c.op}`,
      })),
    ],
    rows,
  } as unknown as QueryResult
}

const line = (series: string | null = null): ChartSpec => ({
  type: 'line',
  x: 'period',
  y: ['gmv', 'order_cnt'],
  series,
  percent: false,
})
const bars: ChartSpec = { type: 'hbar', x: 'channel', y: ['gmv'], series: null, percent: false }

describe('running totals and moving averages as lines', () => {
  it('draws a moving average over its metric', () => {
    const fields = [calc('3日均值', 'moving'), calc('排名', 'rank')]
    const { spec, note } = withCalculations(line(), result(fields), fields, true)
    expect(spec.y).toEqual(['gmv', 'calc_2'])
    expect(spec.faint).toEqual(['gmv'])
    expect(note).toBeNull()
  })

  it('draws running totals alone, since single periods would be flattened', () => {
    const fields = [calc('3日均值', 'moving'), calc('累计', 'running')]
    const { spec, note } = withCalculations(line(), result(fields), fields, true)
    expect(spec.y).toEqual(['calc_3'])
    expect(note).toBe('图中只画出「累计」，「3日均值」见明细数据')
  })

  it('needs one group per line', () => {
    const fields = [calc('累计', 'running', ['area'])]
    const split = withCalculations(line('area'), result(fields), fields, true)
    expect(split.spec.y).toEqual(['calc_2'])
    expect(split.note).toBe('图中只画出「累计」，原指标见明细数据')
    const across = [calc('累计', 'running')]
    const wrong = withCalculations(line('area'), result(across), across, true)
    expect(wrong.spec.y).toEqual(['gmv', 'order_cnt'])
    expect(wrong.note).toContain('需要正好是这个维度')
    expect(withCalculations(line(), result(fields), fields, true).note).toContain('不能设置分组')
  })

  it('needs rows in time order', () => {
    const fields = [calc('累计', 'running')]
    const { spec, note } = withCalculations(line(), result(fields), fields, false)
    expect(spec.y).toEqual(['gmv', 'order_cnt'])
    expect(note).toContain('按时间升序')
  })

  it('leaves the chart alone when the server left the field out', () => {
    const fields = [calc('累计', 'running')]
    expect(withCalculations(line(), result([]), fields, true)).toEqual({ spec: line(), note: null })
    expect(withCalculations(line(), result([]), undefined, true).spec).toEqual(line())
    const share = [calc('占比', 'share')]
    expect(withCalculations(line(), result(share), share, false).note).toBeNull()
  })
})

describe('rankings as bars', () => {
  const fields = [calc('排名', 'rank', [], 'order_cnt')]
  const rows = [
    { channel: '搜索', order_cnt: 5, calc_2: 2 },
    { channel: '直播', order_cnt: 9, calc_2: 1 },
    { channel: '其他', order_cnt: null, calc_2: null },
  ]

  it('orders the ranked metric by rank and labels it', () => {
    const r = result(fields, rows)
    const { spec, note } = withCalculations(bars, r, fields, false)
    expect(spec).toMatchObject({ y: ['order_cnt'], rank: 'calc_2' })
    expect(note).toBeNull()
    const drawn = chartRows(spec, r)
    expect(drawn.map((x) => x.channel)).toEqual(['直播', '搜索', '其他'])
    expect(drawn.map((x) => rankLabel(spec, drawn, String(x.channel)))).toEqual([
      '1. 直播',
      '2. 搜索',
      '其他',
    ])
    expect(chartRows(bars, r)).toBe(r.rows)
  })

  it('stops at the top and says so', () => {
    const many = Array.from({ length: 25 }, (_, i) => ({ channel: `c${i}`, calc_2: 25 - i }))
    const r = result(fields, many)
    const { spec, note } = withCalculations(bars, r, fields, false)
    expect(chartRows(spec, r)).toHaveLength(MAX_RANKED)
    expect(chartRows(spec, r)[0]?.channel).toBe('c24')
    expect(note).toBe('图中只显示前 20 名，共 25 名')
  })

  it('ignores rankings inside groups and bars split by a series', () => {
    const inner = [calc('组内排名', 'rank', ['area'])]
    expect(withCalculations(bars, result(inner, rows), inner, false).spec).toEqual(bars)
    const split = { ...bars, series: 'area' }
    expect(withCalculations(split, result(fields, rows), fields, false).spec).toEqual(split)
  })
})
