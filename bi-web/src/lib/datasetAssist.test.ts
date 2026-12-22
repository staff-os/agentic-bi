import { describe, expect, it } from 'vitest'
import type { DatasetSpec, FieldSpec } from './dataset'
import {
  acceptFinding,
  applyDrafts,
  columnsText,
  findingText,
  joinMatchText,
  openFindings,
  sizeText,
  type ReviewFinding,
} from './datasetAssist'

const field: FieldSpec = {
  key: 'way',
  alias: 'f',
  column: 'way',
  dataType: 'VARCHAR',
  role: 'DIMENSION',
  name: '来源',
  description: '',
  sensitivity: 0,
  hidden: false,
  dimension: 'way',
  suspectedSensitive: false,
}

const spec: DatasetSpec = {
  key: 'visits',
  name: '访问',
  description: '',
  domain: 'trade',
  dataSource: 'warehouse',
  grain: '',
  freshnessSla: '',
  base: { table: 'fct_visit', alias: 'f' },
  joins: [],
  timeField: null,
  fields: [field],
  dimensions: [
    {
      key: 'way',
      name: '来源',
      synonyms: ['渠道来源'],
      type: 'NORMAL',
      parent: null,
      values: [{ value: '搜索', aliases: ['搜'] }],
    },
  ],
  metrics: [],
}

const value: ReviewFinding = {
  id: 'VALUE|way|直播',
  kind: 'VALUE',
  target: 'way',
  name: '来源',
  was: '',
  now: '直播',
}
const type: ReviewFinding = {
  id: 'TYPE|way|INTEGER',
  kind: 'TYPE',
  target: 'way',
  name: '来源',
  was: 'VARCHAR',
  now: 'INTEGER',
}

describe('data changes', () => {
  it('takes findings into the draft, which closes them', () => {
    expect(openFindings(spec, [value, type])).toHaveLength(2)
    const added = acceptFinding(spec, value)
    expect(added.dimensions[0]?.values).toEqual([
      { value: '搜索', aliases: ['搜'] },
      { value: '直播', aliases: [] },
    ])
    expect(openFindings(added, [value, type])).toEqual([type])
    expect(openFindings(acceptFinding(added, type), [value, type])).toEqual([])
    expect(spec.dimensions[0]?.values).toHaveLength(1)
  })

  it('leaves out findings about things the draft no longer has', () => {
    const gone = { ...value, target: 'other' }
    expect(openFindings(spec, [gone])).toEqual([])
    expect(acceptFinding(spec, gone)).toBe(spec)
  })

  it('says what changed', () => {
    expect(findingText(value)).toBe('维度「来源」出现未登记的取值「直播」')
    expect(findingText(type)).toBe('字段「来源」的类型由 VARCHAR 变为 INTEGER')
  })
})

describe('drafted texts', () => {
  it('writes only what was picked and keeps existing synonyms', () => {
    const next = applyDrafts(spec, [
      { field: 'way', description: ' 访客来源 ', dimension: 'way', synonyms: ['引流', '渠道来源'] },
    ])
    expect(next.fields[0]?.description).toBe('访客来源')
    expect(next.dimensions[0]?.synonyms).toEqual(['渠道来源', '引流'])
    expect(
      applyDrafts(spec, [{ field: 'way', description: null, dimension: null, synonyms: ['引流'] }]),
    ).toEqual(spec)
  })
})

describe('table and join texts', () => {
  it('describes sizes, columns and matches', () => {
    expect(sizeText({ rows: 3360, latest: '2026-12-14 00:00:00' })).toBe(
      '3,360 行，数据到 2026-12-14',
    )
    expect(sizeText({ rows: null, latest: null })).toBe('行数未知')
    expect(columnsText([])).toBe('—')
    expect(columnsText(['a', 'b', 'c', 'd', 'e', 'f'])).toBe('a、b、c、d、e 等 6 个')
    expect(
      joinMatchText({
        table: 'dim',
        remarks: null,
        baseColumn: 'a',
        lookupColumn: 'b',
        sampled: 20,
        matched: 19,
        matchRate: 0.95,
        examples: [],
      }),
    ).toBe('95.0%（19/20 个取值）')
  })
})
