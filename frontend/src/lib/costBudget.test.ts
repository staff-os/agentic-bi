import { it, expect } from 'vitest'
import { amount, budgetStatus, blockedReason } from './costBudget'

it('展示微额费用，不舍入为零', () => {
  expect(amount(0.000014)).toBe('¥0.000014')
  expect(amount(0.000000000001)).toBe('¥0.000000000001')
})
it('区分缺价、额度不足和待核实', () => {
  expect(blockedReason('NO_PRICE')).toBe('当前版本未定价')
  expect(blockedReason('LIMIT')).toContain('不足')
  expect(budgetStatus('UNCERTAIN')).toContain('已暂停')
})
