import { describe, expect, it } from 'vitest'
import {
  actionLabel,
  addJoin,
  addSegment,
  bindDimension,
  changed,
  emptyMetric,
  formula,
  groupFields,
  inferAdditivity,
  isSqlBase,
  issuesFor,
  matchRateText,
  parseList,
  removeJoin,
  removeMetric,
  removeSegment,
  replaceJoin,
  segmentProblems,
  setRole,
  shiftDay,
  startSegments,
  tabOf,
  uniqueKey,
  updateDimension,
  updateSegment,
  upsertMetric,
  validateMetric,
  type DatasetSpec,
  type FieldSpec,
  type MetricSpec,
} from './dataset'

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
    joins: [
      {
        table: 'dim_region',
        alias: 'r',
        type: 'LEFT',
        cardinality: 'MANY_TO_ONE',
        keys: [{ baseColumn: 'region_code', lookupColumn: 'region_code' }],
      },
    ],
    timeField: 'dt',
    fields: [
      field('dt', 'TIME', { name: '日期', dataType: 'DATE' }),
      field('channel', 'DIMENSION', { name: '渠道', dimension: 'channel' }),
      field('page_view', 'MEASURE', { name: '浏览量', dataType: 'BIGINT' }),
      field('region_code', 'IDENTIFIER', { hidden: true }),
      field('area', 'DIMENSION', { alias: 'r', name: '大区', dimension: 'area' }),
    ],
    dimensions: [
      { key: 'channel', name: '渠道', synonyms: [], type: 'NORMAL', parent: null, values: [] },
    ],
    metrics: [],
  }
}

function metric(extra: Partial<MetricSpec> = {}): MetricSpec {
  return {
    ...emptyMetric(),
    key: 'pv',
    name: '浏览量',
    aggregation: { function: 'SUM', field: 'page_view' },
    ...extra,
  }
}

describe('text helpers', () => {
  it('parses lists with Chinese and ASCII separators', () => {
    expect(parseList(' 来源， 流量来源,来源、\n渠道 ')).toEqual(['来源', '流量来源', '渠道'])
    expect(parseList('')).toEqual([])
  })

  it('makes unique keys', () => {
    expect(uniqueKey('Region Code', [])).toBe('region_code')
    expect(uniqueKey('channel', ['channel', 'channel_2'])).toBe('channel_3')
    expect(uniqueKey('123', [])).toBe('item')
  })

  it('labels actions and join checks', () => {
    expect(actionLabel('dataset.publish')).toBe('发布')
    expect(actionLabel('other')).toBe('other')
    const ok = {
      completed: true,
      lookupUnique: true,
      duplicates: [],
      sampledRows: 1200,
      matchedRows: 1200,
      matchRate: 1,
      error: null,
    }
    expect(matchRateText(ok)).toBe('键唯一 · 匹配率 100.0%（抽样 1,200 行）')
    expect(matchRateText({ ...ok, lookupUnique: false, duplicates: ['直播'] })).toContain(
      '键不唯一（如 直播）',
    )
    expect(matchRateText({ ...ok, completed: false, error: '超时' })).toBe('未完成检查：超时')
  })
})

describe('fields and dimensions', () => {
  it('groups fields by role in display order', () => {
    expect(groupFields(spec().fields).map(([r, l]) => [r, l.length])).toEqual([
      ['TIME', 1],
      ['DIMENSION', 2],
      ['MEASURE', 1],
      ['IDENTIFIER', 1],
    ])
  })

  it('gives a new dimension field its own dimension and drops unused ones', () => {
    let d = setRole(spec(), 'region_code', 'DIMENSION', ['area', 'channel'])
    expect(d.fields.find((f) => f.key === 'region_code')?.dimension).toBe('region_code')
    expect(d.dimensions.map((x) => x.key)).toEqual(['channel', 'region_code'])
    d = setRole(d, 'region_code', 'IDENTIFIER', [])
    expect(d.dimensions.map((x) => x.key)).toEqual(['channel'])
    expect(setRole(d, 'nope', 'MEASURE', [])).toBe(d)
    expect(setRole(d, 'dt', 'TIME', [])).toBe(d)
  })

  it('clears the time field when it stops being time', () => {
    expect(setRole(spec(), 'dt', 'DIMENSION', []).timeField).toBeNull()
  })

  it('binds to a shared dimension or a new one', () => {
    let d = bindDimension(spec(), 'channel', 'traffic_channel', [])
    expect(d.fields.find((f) => f.key === 'channel')?.dimension).toBe('traffic_channel')
    expect(d.dimensions).toEqual([])
    d = bindDimension(d, 'channel', null, ['channel'])
    expect(d.fields.find((f) => f.key === 'channel')?.dimension).toBe('channel_2')
    expect(bindDimension(d, 'nope', null, [])).toBe(d)
    d = updateDimension(d, 'channel_2', { synonyms: ['来源'] })
    expect(d.dimensions[0]?.synonyms).toEqual(['来源'])
  })

  it('finds issues and the tab they belong to', () => {
    const issues = [
      { level: 'warning' as const, target: 'field:dt', message: 'w' },
      { level: 'error' as const, target: 'field:dt', message: 'e' },
      { level: 'error' as const, target: 'join:r', message: 'j' },
    ]
    expect(issuesFor(issues, 'field:dt').map((i) => i.message)).toEqual(['e', 'w'])
    expect(tabOf({ level: 'error', target: 'join:r', message: '' })).toBe('model')
    expect(tabOf({ level: 'error', target: 'segments', message: '' })).toBe('model')
    expect(tabOf({ level: 'error', target: 'metric:pv', message: '' })).toBe('metrics')
    expect(tabOf({ level: 'error', target: 'dataset', message: '' })).toBe('fields')
    expect(tabOf({ level: 'error', target: 'freshness', message: '' })).toBe('freshness')
  })
})

describe('joins', () => {
  it('adds, replaces and removes joins with their fields', () => {
    const s = spec()
    const join = {
      table: 'dim_channel_group',
      alias: 'g',
      type: 'LEFT' as const,
      cardinality: 'MANY_TO_ONE' as const,
      keys: [{ baseColumn: 'channel', lookupColumn: 'channel' }],
    }
    const groupField = field('channel_group', 'DIMENSION', {
      alias: 'g',
      dimension: 'channel_group',
    })
    let d = addJoin(
      s,
      {
        join,
        fields: [groupField],
        dimensions: [
          {
            key: 'channel_group',
            name: '渠道组',
            synonyms: [],
            type: 'NORMAL',
            parent: null,
            values: [],
          },
        ],
        skipped: [],
      },
      join,
    )
    expect(d.joins).toHaveLength(2)
    expect(d.dimensions.map((x) => x.key)).toContain('channel_group')
    d = replaceJoin(d, { ...join, type: 'INNER' })
    expect(d.joins[1]?.type).toBe('INNER')
    d = removeJoin(d, 'g')
    expect(d.joins).toHaveLength(1)
    expect(d.fields.some((f) => f.alias === 'g')).toBe(false)
    expect(d.dimensions.map((x) => x.key)).toEqual(['channel'])
  })

  it('drops the time field when its table goes', () => {
    const s = { ...spec(), timeField: 'area' }
    expect(removeJoin(s, 'r').timeField).toBeNull()
  })
})

describe('metrics', () => {
  it('adds, replaces and removes metrics', () => {
    let d = upsertMetric(spec(), metric(), null)
    d = upsertMetric(d, metric({ name: '页面浏览量' }), 'pv')
    expect(d.metrics.map((m) => m.name)).toEqual(['页面浏览量'])
    expect(removeMetric(d, 'pv').metrics).toEqual([])
  })

  it('infers additivity from the computation', () => {
    expect(inferAdditivity(metric())).toBe('ADDITIVE')
    expect(
      inferAdditivity(metric({ aggregation: { function: 'COUNT_DISTINCT', field: 'x' } })),
    ).toBe('NON_ADDITIVE')
    expect(
      inferAdditivity(metric({ numerator: { function: 'SUM', field: 'a' }, aggregation: null })),
    ).toBe('NON_ADDITIVE')
  })

  it('describes the formula with field names and conditions', () => {
    const fields = spec().fields
    expect(formula(metric(), fields)).toBe('SUM(浏览量)')
    expect(
      formula(
        metric({
          aggregation: null,
          numerator: { function: 'SUM', field: 'page_view' },
          denominator: { function: 'COUNT', field: '' },
          filters: [
            { field: 'channel', op: 'in', values: ['APP', '小程序'] },
            { field: 'gone', op: 'is_null', values: [] },
          ],
        }),
        fields,
      ),
    ).toBe('SUM(浏览量) / COUNT(?)，条件：渠道 属于 APP、小程序 且 gone 为空')
    expect(formula(metric({ aggregation: null }), fields)).toBe('?')
  })

  it('validates keys, names, fields and conditions', () => {
    const d = upsertMetric(spec(), metric(), null)
    expect(validateMetric(metric({ key: 'gmv' }), d, [], null)).toEqual({})
    expect(validateMetric(metric(), d, [], null).key).toContain('已被使用')
    expect(validateMetric(metric(), d, [], 'pv')).toEqual({})
    expect(validateMetric(metric({ key: 'gmv' }), d, ['gmv'], null).key).toContain('已被使用')
    expect(validateMetric(metric({ key: 'Bad' }), d, [], null).key).toContain('小写字母')
    expect(validateMetric(metric({ key: 'x', name: ' ' }), d, [], null).name).toBeTruthy()
    expect(
      validateMetric(
        metric({ key: 'x', aggregation: { function: 'SUM', field: 'channel' } }),
        d,
        [],
        null,
      ).aggregation,
    ).toContain('只能用于度量字段')
    expect(
      validateMetric(
        metric({ key: 'x', aggregation: { function: 'COUNT', field: 'nope' } }),
        d,
        [],
        null,
      ).aggregation,
    ).toContain('不存在')
    expect(
      validateMetric(
        metric({
          key: 'x',
          aggregation: null,
          numerator: { function: 'SUM', field: 'page_view' },
          denominator: { function: 'SUM', field: '' },
        }),
        d,
        [],
        null,
      ).ratio,
    ).toBe('请选择字段')
    const filters = (f: MetricSpec['filters']) =>
      validateMetric(metric({ key: 'x', filters: f }), d, [], null).filters
    expect(filters([{ field: '', op: 'eq', values: ['1'] }])).toContain('选择字段')
    expect(filters([{ field: 'channel', op: 'regex', values: ['1'] }])).toContain('不支持')
    expect(filters([{ field: 'channel', op: 'between', values: ['1'] }])).toContain('个数')
    expect(filters([{ field: 'channel', op: 'is_null', values: [] }])).toBeUndefined()
  })

  it('detects unsaved changes and SQL base refs', () => {
    const s = spec()
    expect(changed(s, spec())).toBe(false)
    expect(changed(s, { ...s, name: 'x' })).toBe(true)
    expect(isSqlBase({ table: 'fct_trade_di', alias: 'f' })).toBe(false)
    expect(isSqlBase({ table: '', alias: 'f', sql: '   ' })).toBe(false)
    expect(isSqlBase({ table: '', alias: 'f', sql: 'SELECT 1 AS a' })).toBe(true)
  })
})

describe('tables switched by date', () => {
  const split = () => {
    const d = updateSegment(startSegments(spec()), 0, { targetTable: 'fct_traffic_old' })
    return updateSegment(d, 1, { effectiveFrom: '2026-12-01' })
  }

  it('shifts days over month ends and leap days', () => {
    expect(shiftDay('2026-12-01', -1)).toBe('2026-11-30')
    expect(shiftDay('2028-02-28', 1)).toBe('2028-02-29')
    expect(shiftDay('', 1)).toBe('')
  })

  it('starts with the base table as the current one and joins the dates', () => {
    const d = split()
    expect(d.segments).toEqual([
      {
        targetTable: 'fct_traffic_old',
        effectiveFrom: null,
        effectiveTo: '2026-11-30',
        label: null,
      },
      {
        targetTable: 'fct_traffic_di',
        effectiveFrom: '2026-12-01',
        effectiveTo: null,
        label: null,
      },
    ])
    expect(segmentProblems(d)).toEqual([])
    // 改切换日时，相接的一段一起移动。
    const moved = updateSegment(d, 1, { effectiveFrom: '2026-12-05' })
    expect(moved.segments?.[0]?.effectiveTo).toBe('2026-12-04')
    const back = updateSegment(moved, 0, { effectiveTo: '2026-11-30' })
    expect(back.segments?.[1]?.effectiveFrom).toBe('2026-12-01')
  })

  it('leaves dates alone that were set apart on purpose', () => {
    const gap = updateSegment(split(), 0, { effectiveTo: null })
    const apart = {
      ...gap,
      segments: gap.segments?.map((s, i) => (i === 0 ? { ...s, effectiveTo: '2026-11-20' } : s)),
    }
    const moved = updateSegment(apart, 1, { effectiveFrom: '2026-12-03' })
    expect(moved.segments?.[0]?.effectiveTo).toBe('2026-11-20')
    expect(segmentProblems(moved)).toEqual(['2026-11-21 至 2026-12-02 没有对应的底表'])
    expect(updateSegment(moved, 9, { label: 'x' })).toBe(moved)
  })

  it('says what is wrong before anything is sent', () => {
    expect(segmentProblems(spec())).toEqual([])
    expect(segmentProblems(startSegments(spec()))).toEqual(['请为每一段选择底表'])
    const undated = updateSegment(startSegments(spec()), 0, { targetTable: 'fct_traffic_old' })
    expect(segmentProblems(undated)[0]).toContain('重叠')
    const overlap = {
      ...split(),
      segments: split().segments?.map((s, i) =>
        i === 0 ? { ...s, effectiveTo: '2026-12-01' } : s,
      ),
    }
    expect(segmentProblems(overlap)[0]).toContain('重叠')
    const noBase = updateSegment(split(), 1, { targetTable: 'fct_other' })
    expect(segmentProblems(noBase)).toEqual(['主表 fct_traffic_di 须是其中一段'])
    const reversed = updateSegment(split(), 0, { effectiveFrom: '2026-12-31' })
    expect(segmentProblems(reversed)).toEqual(['结束日期不能早于起始日期'])
  })

  it('adds after the last one and stops switching below two', () => {
    const closed = updateSegment(split(), 1, { effectiveTo: '2026-12-31' })
    const three = addSegment(closed)
    expect(three.segments?.[2]?.effectiveFrom).toBe('2027-01-01')
    expect(removeSegment(three, 2).segments).toHaveLength(2)
    expect(removeSegment(split(), 0).segments).toEqual([])
    expect(changed(split(), spec())).toBe(true)
  })
})
