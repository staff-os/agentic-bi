import { describe, expect, it } from 'vitest'
import { amount, percent, goalWidget, progressRequest } from './goalProgress'
describe('经营目标进度', () => {
  it('保留超大金额精度，空值不补零', () => {
    expect(amount('1234567890123456789012.34')).toBe('1,234,567,890,123,456,789,012.34')
    expect(amount(null)).toBe('—')
    expect(amount('-1200.00')).toBe('-1,200.00')
    expect(percent(null)).toBe('—')
    expect(percent('0.010050')).toBe('1.01%')
    expect(percent('-0.033333')).toBe('-3.33%')
    expect(percent('1.150000')).toBe('115.00%')
  })
  it('两版只比较一次实绩，历史时点不能省略', () => {
    expect(progressRequest('s', '01', 'BOTH', '', '')).toEqual({
      planId: 's',
      orgId: '01',
      selectors: [{ type: 'ORIGINAL' }, { type: 'CURRENT' }],
    })
    expect(() => progressRequest('s', '01', 'AS_OF', '', '')).toThrow()
    expect(
      progressRequest('s', '01', 'AS_OF', '2026-12-01', '2026-12-01T06:00Z').selectors[0],
    ).toEqual({ type: 'AS_OF', asOf: '2026-12-01T06:00:00.000Z' })
  })
  it('组件仅持有引用且不跟随全局时间', () => {
    const w = goalWidget('gpr_0123456789abcdef')
    expect(w.followTime).toBe(false)
    expect(w.linkage).toBe(false)
    expect(w.query).toBeUndefined()
    expect(w.goalRef).toBe('gpr_0123456789abcdef')
  })
})
