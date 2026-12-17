import { describe, expect, it } from 'vitest'
import {
  FUNCTIONS,
  calcField,
  calcSummary,
  expressionCalc,
  insertAt,
  isCalc,
  numeric,
  parseBreaks,
  rangeNames,
  removeCalcField,
  toggleValue,
  ungrouped,
  upsertCalcField,
  usersOf,
} from './calc'
import type { Calc, DatasetSpec, FieldSpec } from './dataset'

function field(key: string, role: FieldSpec['role'], extra: Partial<FieldSpec> = {}): FieldSpec {
  return {
    key,
    alias: 'f',
    column: key,
    dataType: 'VARCHAR',
    role,
    name: key,
    description: '',
    sensitivity: 0,
    hidden: false,
    dimension: null,
    suspectedSensitive: false,
    ...extra,
  }
}

function spec(): DatasetSpec {
  return {
    key: 'traffic',
    name: '流量',
    description: '',
    domain: 'trade',
    dataSource: 'warehouse',
    grain: '',
    freshnessSla: '',
    base: { table: 'fct_traffic_di', alias: 'f' },
    joins: [],
    timeField: 'dt',
    fields: [
      field('dt', 'TIME', { name: '日期', dataType: 'DATE' }),
      field('channel', 'DIMENSION', { name: '渠道', dimension: 'channel' }),
      field('visitor_cnt', 'MEASURE', { name: '访客数', dataType: 'INTEGER' }),
      field('bounce_cnt', 'MEASURE', { name: '跳出访客数', dataType: 'INTEGER' }),
    ],
    dimensions: [
      { key: 'channel', name: '渠道', synonyms: [], type: 'NORMAL', parent: null, values: [] },
    ],
    metrics: [],
  }
}

const group = (source: string, mode: 'values' | 'ranges', names: string[]): Calc => ({
  kind: 'group',
  expression: null,
  source,
  mode,
  groups: names.map((name) => ({ name, values: [] })),
  breaks: [],
  other: '其他',
})

describe('calculated fields', () => {
  it('builds, adds, edits and removes calculated fields', () => {
    const d = spec()
    const engaged = calcField(d, {
      key: 'engaged',
      name: '有效访客数',
      role: 'MEASURE',
      sensitivity: 0,
      calc: expressionCalc('[访客数] - [跳出访客数]'),
    })
    expect(engaged).toMatchObject({ alias: 'f', column: '', dimension: null })
    expect(isCalc(engaged)).toBe(true)
    expect(isCalc(d.fields[0] as FieldSpec)).toBe(false)

    const withMeasure = upsertCalcField(d, engaged, null, [])
    expect(withMeasure.fields.map((f) => f.key)).toContain('engaged')
    expect(withMeasure.dimensions).toHaveLength(1)

    const cat = calcField(d, {
      key: 'channel_cat',
      name: '渠道大类',
      role: 'DIMENSION',
      sensitivity: 0,
      calc: group('channel', 'values', ['内容', '搜索']),
    })
    const withDim = upsertCalcField(withMeasure, cat, null, ['channel_cat'])
    const bound = withDim.fields.find((f) => f.key === 'channel_cat')
    expect(bound?.dimension).toBe('channel_cat_2')
    expect(withDim.dimensions.map((x) => x.key)).toEqual(['channel', 'channel_cat_2'])

    const renamed = upsertCalcField(withDim, { ...cat, name: '渠道类型' }, 'channel_cat', [])
    expect(renamed.fields.find((f) => f.key === 'channel_cat')).toMatchObject({
      name: '渠道类型',
      dimension: 'channel_cat_2',
    })
    const asMeasure = upsertCalcField(
      renamed,
      { ...engaged, name: '有效' },
      'engaged',
      [],
    ).fields.find((f) => f.key === 'engaged')
    expect(asMeasure?.dimension).toBeNull()

    const removed = removeCalcField(renamed, 'channel_cat')
    expect(removed.fields.some((f) => f.key === 'channel_cat')).toBe(false)
    expect(removed.dimensions.map((x) => x.key)).toEqual(['channel'])
  })

  it('summarises how fields are computed', () => {
    const d = spec()
    const fields = d.fields
    expect(calcSummary(fields[0] as FieldSpec, fields)).toBe('')
    expect(
      calcSummary(field('n', 'MEASURE', { calc: expressionCalc('[访客数] - 1') }), fields),
    ).toBe('计算：[访客数] - 1')
    expect(
      calcSummary(
        field('n', 'MEASURE', { calc: { ...expressionCalc(''), expression: null } }),
        fields,
      ),
    ).toBe('计算：')
    expect(
      calcSummary(
        field('g', 'DIMENSION', { calc: group('channel', 'values', ['a', 'b']) }),
        fields,
      ),
    ).toBe('分组：渠道 → 2 组')
    expect(
      calcSummary(
        field('g', 'DIMENSION', { calc: group('visitor_cnt', 'ranges', ['a', 'b', 'c']) }),
        fields,
      ),
    ).toBe('分档：访客数 → 3 档')
    expect(
      calcSummary(
        field('g', 'DIMENSION', { calc: { ...group('gone', 'values', []), source: null } }),
        fields,
      ),
    ).toBe('分组： → 0 组')
    expect(
      calcSummary(field('g', 'DIMENSION', { calc: group('gone', 'values', []) }), fields),
    ).toBe('分组：gone → 0 组')
  })

  it('lists what uses a field', () => {
    const d: DatasetSpec = {
      ...spec(),
      fields: [
        ...spec().fields,
        field('engaged', 'MEASURE', { name: '有效访客数', calc: expressionCalc('[访客数] - 1') }),
        field('half', 'MEASURE', { name: '一半', calc: expressionCalc('[engaged] / 2') }),
        field('cat', 'DIMENSION', { name: '渠道大类', calc: group('engaged', 'values', []) }),
      ],
      metrics: [
        {
          key: 'm1',
          name: '有效访客总数',
          synonyms: [],
          description: '',
          aggregation: { function: 'SUM', field: 'engaged' },
          numerator: null,
          denominator: null,
          filters: [],
          additivity: 'ADDITIVE',
          unit: '',
          format: 'number',
          polarity: 'HIGHER_BETTER',
        },
        {
          key: 'm2',
          name: '过滤指标',
          synonyms: [],
          description: '',
          aggregation: { function: 'SUM', field: 'visitor_cnt' },
          numerator: null,
          denominator: null,
          filters: [{ field: 'engaged', op: 'gt', values: ['0'] }],
          additivity: 'ADDITIVE',
          unit: '',
          format: 'number',
          polarity: 'HIGHER_BETTER',
        },
      ],
    }
    expect(usersOf(d, 'engaged')).toEqual([
      '指标「有效访客总数」',
      '指标「过滤指标」',
      '字段「一半」',
      '字段「渠道大类」',
    ])
    expect(usersOf(d, 'visitor_cnt')).toEqual(['指标「过滤指标」', '字段「有效访客数」'])
    expect(usersOf(d, 'dt')).toEqual(['主时间字段'])
    expect(usersOf(d, 'missing')).toEqual([])
  })

  it('inserts at the caret, parses boundaries and names ranges', () => {
    expect(insertAt('a + b', 4, 5, '[访客数]')).toEqual({ text: 'a + [访客数]', caret: 9 })
    expect(parseBreaks('100, 500')).toEqual([100, 500])
    expect(parseBreaks('100，500、1000')).toEqual([100, 500, 1000])
    expect(parseBreaks('')).toBeNull()
    expect(parseBreaks('a, 1')).toBeNull()
    expect(parseBreaks('500, 100')).toBeNull()
    expect(rangeNames([100, 500])).toEqual(['< 100', '100–500', '≥ 500'])
    expect(rangeNames([])).toEqual([])
  })

  it('keeps each value in one group', () => {
    const groups = [
      { name: '内容', values: ['直播'] },
      { name: '搜索', values: [] },
    ]
    const moved = toggleValue(groups, 1, '直播', true)
    expect(moved).toEqual([
      { name: '内容', values: [] },
      { name: '搜索', values: ['直播'] },
    ])
    expect(toggleValue(moved, 1, '直播', false)[1]?.values).toEqual([])
    expect(ungrouped(['直播', '搜索', '推荐'], moved)).toEqual(['搜索', '推荐'])
  })

  it('knows which fields can be split into ranges and documents functions', () => {
    expect(numeric(field('a', 'MEASURE'))).toBe(true)
    expect(numeric(field('a', 'DIMENSION', { dataType: 'BIGINT' }))).toBe(true)
    expect(numeric(field('a', 'DIMENSION'))).toBe(false)
    expect(FUNCTIONS.map((f) => f.name)).toContain('DATEDIFF')
  })
})
