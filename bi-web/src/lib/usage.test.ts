import { describe, expect, it } from 'vitest'
import {
  draftProblem,
  hintsOf,
  usageLevel,
  usagePeriod,
  warningsOf,
  type UsageRuleDraft,
} from './usage'

const draft: UsageRuleDraft = {
  text: '3 月线下数据不完整',
  metrics: ['gmv'],
  dimensions: [],
  from: null,
  to: null,
  level: 'WARN',
}

describe('usage rules', () => {
  it('puts warnings above the figures and notes below them', () => {
    const notes = [
      { level: 'WARN' as const, text: '数据不完整' },
      { level: 'NOTE' as const, text: '按支付日统计' },
    ]
    expect(warningsOf(notes)).toEqual(['数据不完整'])
    expect(hintsOf(notes)).toEqual(['按支付日统计'])
    expect(warningsOf(undefined)).toEqual([])
  })

  it('says what is missing before saving', () => {
    expect(draftProblem(draft)).toBeNull()
    expect(draftProblem({ ...draft, text: ' ' })).toBe('请填写说明内容')
    expect(draftProblem({ ...draft, metrics: [] })).toBe('请至少选择一个指标或维度')
    expect(draftProblem({ ...draft, level: 'BLOCK', metrics: [], dimensions: ['area'] })).toBe(
      '拦截必须指定指标',
    )
    expect(draftProblem({ ...draft, from: '2026-03-05', to: '2026-03-01' })).toBe(
      '结束日期不能早于开始日期',
    )
  })

  it('writes the period out', () => {
    expect(usagePeriod({ from: null, to: null })).toBe('不限')
    expect(usagePeriod({ from: '2026-03-01', to: '2026-03-05' })).toBe('2026-03-01 至 2026-03-05')
    expect(usagePeriod({ from: '2026-03-01', to: '2026-03-01' })).toBe('2026-03-01')
    expect(usagePeriod({ from: '2026-03-01', to: null })).toBe('2026-03-01 起')
    expect(usagePeriod({ from: null, to: '2026-03-05' })).toBe('截至 2026-03-05')
    expect(usageLevel('BLOCK')).toBe('拦截')
  })
})
