import { describe, expect, it } from 'vitest'
import { effectiveQuery, remainingWarnings, resultTime } from './queryTime'
import type { QueryResult } from './types'

function sample(warnings: string[], start?: string, end = start): QueryResult {
  return {
    resultId: 'r',
    status: 'ok',
    columns: [],
    rows: [],
    rowCount: 0,
    truncated: false,
    warnings,
    lineage: {
      datasets: ['sales'],
      calibers: [],
      unverified: false,
      resolvedTime: start && end ? { start, end } : null,
    },
  }
}

describe('实际统计范围', () => {
  it('复用实际执行的查询，不改写原问；兼容旧回答', () => {
    const query = { version: 'semq/v1', metrics: [{ metric: 'gmv' }], dimensions: [] }
    const actual = { ...query, time: { range: { relative: 'this_month' } } }
    expect(effectiveQuery({ effectiveQuery: actual, query })).toBe(actual)
    expect(effectiveQuery({ query })).toBe(query)
    expect(effectiveQuery({ source: 'ontology', query, effectiveQuery: actual })).toBeUndefined()
    expect(effectiveQuery(undefined)).toBeUndefined()
  })
  it('来源行说明默认依据和实际日期，堆叠提示只保留其他警告', () => {
    const result = sample(['默认时间：按月统计', '口径调整'], '2026-01-01', '2026-01-08')
    expect(resultTime(result)).toBe('本期 2026-01-01 至 2026-01-08 · 默认时间：按月统计')
    expect(remainingWarnings(result)).toEqual(['口径调整'])
    expect(resultTime(sample([], '2026-01-08'))).toBe('本期 2026-01-08 至 2026-01-08')
  })
  it('快照只能显示实际单日，缺证据时不编造日期，文件整表另行标注', () => {
    const reason = ['默认时间：最新可用快照']
    expect(resultTime(sample(reason, '2023-05-09'))).toBe(
      '快照日 2023-05-09 · 默认时间：最新可用快照',
    )
    expect(resultTime(sample(reason))).not.toContain('快照日')
    expect(resultTime(sample([]))).toBe('')
    expect(resultTime(sample([]), true)).toBe('不限日期')
  })
})
