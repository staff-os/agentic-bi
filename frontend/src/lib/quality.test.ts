import { describe, expect, it } from 'vitest'
import {
  qualityText,
  needsAttention,
  qualityLine,
  qualityProblem,
  type QualityResult,
  type QualityRule,
} from './quality'

const rule = (over: Partial<QualityRule>): QualityRule => ({
  enabled: true,
  nulls: [],
  keys: [],
  rowChange: null,
  ...over,
})

const result = (over: Partial<QualityResult>): QualityResult => ({
  checkedAt: '2026-12-15T01:00:00Z',
  day: '2026-12-14',
  rows: 10,
  findings: [],
  failing: [],
  error: null,
  ...over,
})

describe('quality rules', () => {
  it('need at least one check, within limits', () => {
    expect(qualityProblem(rule({}))).toContain('至少')
    expect(qualityProblem(rule({ enabled: false }))).toBeNull()
    expect(qualityProblem(rule({ keys: ['id'] }))).toBeNull()
    expect(qualityProblem(rule({ keys: ['a', 'b', 'c', 'd', 'e', 'f'] }))).toContain('5')
    expect(qualityProblem(rule({ nulls: [{ field: 'a', maxPercent: 100 }] }))).toContain('空值率')
    expect(qualityProblem(rule({ rowChange: 5 }))).toContain('10 到 500')
    expect(qualityProblem(rule({ rowChange: Number.NaN }))).toContain('10 到 500')
  })
})

describe('quality results', () => {
  it('say what was checked and what failed', () => {
    expect(qualityLine(result({}))).toBe('检查了2026-12-14 的数据，没有发现问题')
    expect(qualityLine(result({ day: null, failing: ['keys'] }))).toBe('检查了整张表，1 项未通过')
    expect(qualityLine(result({ error: '超时' }))).toBe('检查未完成：超时')
  })
})

it('部分日期的检查通过不等于整周通过', () => {
  const partial = {
    outcome: 'PASS',
    coverage: 'PARTIAL',
    requestedDays: 7,
    checkedDays: 1,
    decision: 'NOTICE',
    reasons: [],
  } as const
  const q = { ...partial, reasons: [] }
  expect(qualityText(q)).toContain('7 天中的 1 天')
  expect(needsAttention(q)).toBe(true)
  expect(qualityText({ ...q, decision: 'HOLD' })).toContain('暂停自动结论')
  expect(needsAttention(null)).toBe(false)
})
