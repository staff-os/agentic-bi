import { describe, expect, it } from 'vitest'
import { alertFromAnswer, canAlertOn } from './alertFromAnswer'
import type { FilterNode, SemanticQuery } from './dashboard'
import { alertQueryProblem, alertSpec } from './monitor'
import type { Catalog } from './types'

const dims = ['area', 'province', 'channel', 'd1', 'd2', 'd3']
const names: Record<string, string> = { area: '大区', province: '省份', channel: '渠道' }
const catalog = {
  version: 1,
  metrics: [{ key: 'gmv', name: 'GMV' }],
  dimensions: dims.map((key) => ({ key, name: names[key] ?? key, synonyms: [], values: [] })),
  verifiedQuestions: [],
} as unknown as Catalog

const query = (over: Partial<SemanticQuery> = {}): SemanticQuery => ({
  version: 'semq/v1',
  metrics: [{ metric: 'gmv' }],
  dimensions: [],
  time: { range: { relative: 'last_week' } },
  ...over,
})
const from = (over: Partial<SemanticQuery>, chips: { kind: string; label: string }[] = []) =>
  alertFromAnswer(query(over), catalog, chips, 'alice')

describe('alert from an answer', () => {
  it('needs exactly one metric', () => {
    expect(canAlertOn(query())).toBe(true)
    expect(canAlertOn(undefined)).toBe(false)
    expect(canAlertOn(query({ time: {} }))).toBe(false)
    expect(() => from({ time: undefined })).toThrow(/告警/)
    expect(canAlertOn(query({ metrics: [{ metric: 'gmv' }, { metric: 'cnt' }] }))).toBe(false)
  })

  it('brings the metric, values, split and comparison, with nothing left out', () => {
    const { form, dropped } = from({
      dimensions: [{ dimension: 'channel' }],
      filters: { field: 'area', op: 'eq', value: '华东' },
      time: { range: { relative: 'last_month' }, compare: ['yoy'] },
    })
    expect(dropped).toEqual([])
    expect(form.name).toBe('华东GMV·按渠道告警')
    expect(alertQueryProblem(form)).toBeNull()
    expect(alertSpec(form)).toMatchObject({
      metric: 'gmv',
      grain: 'month',
      where: { area: ['华东'] },
      splitBy: 'channel',
      condition: { kind: 'change', compare: 'yoy' },
      recipients: ['alice'],
    })
  })

  it('says that single records, either-or values and streaks are left out', () => {
    const { form, dropped } = from(
      {
        dimensions: [{ dimension: 'area' }],
        filters: {
          and: [
            { field: 'pay_amount', op: 'gt', value: 500 },
            {
              or: [
                { field: 'area', op: 'in', value: ['华东'] },
                { field: 'channel', op: 'in', value: ['直播'] },
              ],
            },
          ],
        },
        derived: [{ name: 's', expr: 'falls(gmv, 2)' }],
        options: { rollup: 'detail' },
      },
      [{ kind: 'threshold', label: '支付金额超过500' }],
    )
    expect(form.where).toEqual({})
    expect(dropped.join('\n')).toContain('支付金额超过500')
    expect(dropped.join('\n')).toContain('大区属于华东 或 渠道属于直播')
    expect(dropped.join('\n')).toContain('计算列')
    expect(dropped.join('\n')).toContain('「明细」')
  })

  it('names dates, limits and exclusions it cannot hold', () => {
    const { form, dropped } = from(
      {
        dimensions: [{ dimension: 'province' }],
        filters: {
          and: [
            { field: 'channel', op: 'ne', value: '直播' },
            { field: 'area', op: 'in', value: ['华东', '华南'] },
          ],
        },
        having: { field: 'gmv', op: 'gt', value: 10000 },
        time: { range: { start: '2026-11-01', end: '2026-11-30' } },
      },
      [
        { kind: 'time', label: '2026年11月' },
        { kind: 'threshold', label: 'GMV超过1万' },
      ],
    )
    expect(form.where).toEqual({ area: ['华东', '华南'] })
    expect(form.splitBy).toBe('province')
    expect(dropped).toHaveLength(3)
    expect(dropped[0]).toContain('「渠道不含直播」')
    expect(dropped[1]).toContain('「GMV超过1万」')
    expect(dropped[2]).toContain('「2026年11月」')
    expect(
      from({ time: { range: { start: '2026-11-01', end: '2026-11-30' } } }).dropped[0],
    ).toContain('2026-11-01 至 2026-11-30')
  })

  it('says that a kind of day is left out', () => {
    const { dropped } = from({ time: { range: { relative: 'last_month' }, days: 'workday' } })
    expect(dropped).toHaveLength(1)
    expect(dropped[0]).toContain('只看工作日')
  })

  it('never widens a filter it cannot repeat', () => {
    const filters: [FilterNode, string][] = [
      [
        {
          or: [
            { field: 'area', op: 'eq', value: '华东' },
            { field: 'channel', op: 'eq', value: '直播' },
          ],
        },
        '大区等于华东 或 渠道等于直播',
      ],
      [{ field: 'is_test', op: 'eq', value: 0 }, 'is_test等于0'],
      [{ field: 'area', op: 'is_null', value: true }, '大区为空'],
      [{ field: 'area', op: 'in', value: [] }, '大区属于'],
    ]
    for (const [f, text] of filters) {
      const { form, dropped } = from({ filters: f })
      expect(form.where).toEqual({})
      expect(dropped).toHaveLength(1)
      expect(dropped[0]).toContain(`「${text}」`)
    }
    const twice = from({
      filters: {
        and: [
          { field: 'area', op: 'in', value: ['华东', '华南'] },
          { field: 'area', op: 'eq', value: '华东' },
        ],
      },
    })
    expect(twice.form.where).toEqual({ area: ['华东', '华南'] })
    expect(twice.dropped).toHaveLength(1)
    const many = from({
      filters: { and: dims.map((field) => ({ field, op: 'eq', value: 'x' })) },
    })
    expect(Object.keys(many.form.where)).toHaveLength(5)
    expect(many.dropped).toEqual(['筛选「d3等于x」：告警最多 5 个维度条件'])
  })

  it('splits by one dimension that is not a condition', () => {
    const { form, dropped } = from({
      dimensions: [
        { dimension: 'area' },
        { dimension: 'channel' },
        { dimension: 'province' },
        { dimension: 'gone' },
      ],
      filters: { field: 'area', op: 'in', value: ['华东', '华南'] },
    })
    expect(form.splitBy).toBe('channel')
    expect(alertQueryProblem(form)).toBeNull()
    expect(dropped.map((d) => d.split('：')[0])).toEqual([
      '按「大区」拆分',
      '按「省份」拆分',
      '按「gone」拆分',
    ])
    expect(from({ dimensions: [{ dimension: 'area', level: 'province' }] }).form.splitBy).toBe(
      'province',
    )
  })

  it('explains trends, open periods, other comparisons, rankings and calibers', () => {
    const trend = from({ time: { grain: 'day', range: { relative: 'last_n_days', n: 7 } } }, [
      { kind: 'time', label: '近7天' },
      { kind: 'grain', label: '日趋势' },
    ])
    expect(trend.form.grain).toBe('day')
    expect(trend.dropped[0]).toBe('时间「近7天」：告警定期检查刚结束的一个周期，已设为检查昨天')
    expect(trend.dropped[1]).toContain('「日趋势」')
    expect(from({ time: { range: { relative: 'this_month' } } }).dropped[0]).toContain('检查上月')
    expect(from({ time: { range: { relative: 'last_week' }, compare: ['mom'] } }).dropped).toEqual([
      '对比「月环比」：不适用于这个检查周期',
    ])
    const rolling = { range: { relative: 'last_n_days', n: 30 }, compare: ['pop'] }
    expect(from({ time: rolling }).dropped).toContain('对比「环比上期」：不适用于这个检查周期')
    const ranked = from({
      metrics: [{ metric: 'gmv', caliber: 'gmv@v1' }],
      dimensions: [{ dimension: 'area' }],
      derived: [{ name: 'x', expr: 'gmv / 2' }],
      limit: 5,
    })
    const share = from(
      {
        dimensions: [{ dimension: 'area' }],
        derived: [
          { name: 'gmv_share', expr: 'share(gmv)' },
          { name: 'gmv_vs_average', expr: 'vs_average(gmv)' },
          { name: 'gmv_rank_bottom', expr: 'rank_bottom(gmv)' },
        ],
        having: { field: 'gmv_vs_average', op: 'gt', value: 0 },
      },
      [
        { kind: 'calc', label: '占比' },
        { kind: 'threshold', label: 'GMV高于平均值' },
      ],
    )
    expect(share.dropped).toHaveLength(2)
    expect(share.dropped[0]).toContain('「GMV高于平均值」')
    expect(share.dropped[1]).toBe('「占比」：告警只判断指标本身')
    expect(ranked.dropped).toHaveLength(3)
    expect(ranked.dropped.join()).toMatch(/gmv@v1.*计算列.*前 5 行/)
  })
})
