import { describe, expect, it } from 'vitest'
import type { DatasetSummary, Options } from './dataset'
import {
  catalogDatasets,
  datasetThrough,
  filterDatasets,
  initialDatasetCatalog,
  sourceChoices,
} from './datasetCatalog'
import type { DatasetFreshness } from './freshness'
import type { QualitySummary } from './quality'

const options: Options = {
  dataSources: ['west', 'east'].map((key) => ({
    key,
    name: '区域仓',
    type: 'PostgreSQL',
    builtIn: false,
  })),
  domains: [],
  dimensions: [],
  metrics: [],
}
function dataset(key: string, over: Partial<DatasetSummary> = {}): DatasetSummary {
  return {
    key,
    name: '销售日报',
    domain: 'trade',
    dataSource: 'west',
    baseTable: 'fct_sales',
    status: 'PUBLISHED',
    fields: 10,
    metrics: 3,
    updatedBy: 'sam',
    updatedAt: null,
    ...over,
  }
}
function late(dataset: string): DatasetFreshness {
  return {
    dataset,
    name: '销售日报',
    dataSource: 'west',
    status: 'LATE',
    statusLabel: '延迟',
    rule: 'T+1 08:00',
    ruleText: null,
    probeable: true,
    latest: '2026-12-13',
    expected: '2026-12-14',
    note: null,
    checkedAt: null,
    changedAt: null,
    notifiedAt: null,
  }
}
function failed(dataset: string): QualitySummary {
  return { dataset, outcome: 'FAIL', failing: 2, checkedAt: '2026-12-15T09:00:00Z' }
}
const initial = initialDatasetCatalog

describe('数据集目录', () => {
  it('按标识区分同名来源，为其他来源保留符合条件的数量', () => {
    const rows = catalogDatasets(
      [
        dataset('west_sales'),
        dataset('east_sales', { dataSource: 'east' }),
        dataset('cost', { baseTable: 'fct_cost' }),
      ],
      options,
      [],
      [],
    )
    expect(sourceChoices(rows)).toEqual([
      { key: 'west', label: '区域仓 · west' },
      { key: 'east', label: '区域仓 · east' },
    ])
    expect(sourceChoices(rows.slice(0, 1))).toEqual([{ key: 'west', label: '区域仓' }])
    const result = filterDatasets(rows, { ...initial, q: ' FCT_SALES ', source: 'east' })
    expect(result.shown.map((d) => d.key)).toEqual(['east_sales'])
    expect([...result.counts]).toEqual([
      ['west', 1],
      ['east', 1],
    ])
    expect(filterDatasets(rows, { ...initial, q: 'WEST_SALES' }).shown).toEqual([rows[0]])
    expect(filterDatasets(rows, { ...initial, q: '日报', source: 'west' }).shown).toHaveLength(2)
  })
  it('同时延迟和质量失败只记一次，未完成检查不计为失败', () => {
    const rows = catalogDatasets(
      [
        dataset('both', { status: 'CHANGED' }),
        dataset('other', { status: 'CODE', dataSource: 'east' }),
        dataset('unknown'),
      ],
      options,
      [late('both')],
      [failed('both'), failed('other'), { ...failed('unknown'), outcome: 'UNKNOWN', failing: 0 }],
    )
    expect(filterDatasets(rows, { ...initial, attention: true }).issues).toBe(2)
    expect(filterDatasets(rows, { ...initial, source: 'west', attention: true }).shown).toEqual([
      rows[0],
    ])
    expect(filterDatasets(rows, { ...initial, status: 'CODE', attention: true }).shown).toEqual([
      rows[1],
    ])
    expect(filterDatasets(rows, { ...initial, freshness: 'LATE' }).shown).toEqual([rows[0]])
  })
  it('草稿与发布失败项不能借用同名已发布模型的时效和质量记录', () => {
    const entries = [dataset('draft', { status: 'DRAFT' }), dataset('failed', { status: 'FAILED' })]
    const rows = catalogDatasets(
      entries,
      options,
      entries.map((d) => late(d.key)),
      entries.map((d) => failed(d.key)),
    )
    expect(rows.every((d) => !d.freshness && !d.quality)).toBe(true)
    expect(filterDatasets(rows, { ...initial, attention: true }).shown).toEqual([rows[1]])
    expect(filterDatasets(rows, { ...initial, freshness: 'UNDECLARED' }).shown).toEqual([])
  })
  it('时效未知、未声明和确认无数据在两种视图中分开显示', () => {
    const empty = { ...late('a'), latest: null }
    for (const full of [false, true]) {
      expect(datasetThrough(empty, full)).toBe('无数据')
      expect(datasetThrough({ ...empty, status: 'UNKNOWN', statusLabel: '未知' }, full)).toBe(
        '未知',
      )
      expect(datasetThrough({ ...empty, status: 'UNDECLARED', statusLabel: '未声明' }, full)).toBe(
        '未声明',
      )
    }
    const hourly = { ...late('a'), latestAt: '2026-12-13T02:00:00' }
    expect(datasetThrough(hourly, true)).toBe('2026-12-13 02:00')
    expect(datasetThrough(hourly)).toBe('12-13 02:00')
  })
  it('整日的覆盖范围晚于当天任意小时，早于次日', () => {
    const rows = catalogDatasets(
      ['daily', 'early', 'late', 'next'].map((key) => dataset(key)),
      options,
      [
        late('daily'),
        { ...late('early'), latestAt: '2026-12-13T02:00:00' },
        { ...late('late'), latestAt: '2026-12-13T23:00:00' },
        { ...late('next'), latest: '2026-12-14', latestAt: '2026-12-14T00:00:00' },
      ],
      [],
    )
    expect(filterDatasets(rows, { ...initial, sort: 'latest' }).shown.map((r) => r.key)).toEqual([
      'early',
      'late',
      'daily',
      'next',
    ])
  })
  it('按数据截至和模型更新时间分别排序，缺失值排最后，不改变原数据', () => {
    const rows = catalogDatasets(
      [
        dataset('missing', { dataSource: 'other' }),
        dataset('a', { updatedAt: '2026-12-15T08:00:00Z' }),
        dataset('b', { updatedAt: '2026-12-14T06:00:00Z' }),
      ],
      options,
      [late('a'), { ...late('b'), latestAt: '2026-12-14T02:00:00', latest: '2026-12-14' }],
      [],
    )
    expect(rows[0]?.sourceLabel).toBe('other')
    for (const descending of [true, false]) {
      const latest = filterDatasets(rows, { ...initial, sort: 'latest', descending })
      const updated = filterDatasets(rows, { ...initial, sort: 'updatedAt', descending })
      expect(latest.shown.map((r) => r.key)).toEqual(
        descending ? ['b', 'a', 'missing'] : ['a', 'b', 'missing'],
      )
      expect(updated.shown.map((r) => r.key)).toEqual(
        descending ? ['a', 'b', 'missing'] : ['b', 'a', 'missing'],
      )
    }
    expect(rows.map((r) => r.key)).toEqual(['missing', 'a', 'b'])
    expect(filterDatasets(rows, { ...initial, source: 'east' }).shown).toEqual([])
  })
})
