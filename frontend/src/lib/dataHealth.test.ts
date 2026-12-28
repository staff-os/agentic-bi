import { it, expect } from 'vitest'
import { WidgetBatches, needsReview, qualityRange, type DataHealthRow } from './dataHealth'

it('未覆盖、未完成、延迟、暂停自动判断和同步失败都需要核实', () => {
  const healthy: DataHealthRow = {
    key: 'a',
    name: '测试',
    freshness: 'FRESH',
    policyVersion: 0,
    ruleVersion: 1,
    fromDay: '2026-12-02',
    throughDay: '2026-12-04',
    outcome: 'PASS',
    coverage: 'FULL',
    held: false,
    incomplete: false,
  }
  expect(needsReview(healthy)).toBe(false)
  for (const diff of [
    { freshness: 'LATE' },
    { freshness: 'UNDECLARED' },
    { held: true },
    { outcome: 'UNKNOWN' },
    { coverage: 'PARTIAL' },
    { syncState: 'FAILED' },
  ]) {
    expect(needsReview({ ...healthy, ...diff })).toBe(true)
  }
  expect(qualityRange({ ...healthy, coverage: 'PARTIAL', checkedDays: 1, requestedDays: 3 })).toBe(
    '1 / 3 天',
  )
  expect(qualityRange({ ...healthy, incomplete: true })).toBe('尚未完成')
})

it('同批组件共享匿名编号，不同看板、筛选及刷新不混算', () => {
  const one = new WidgetBatches()
  const state = { name: '筛选值' }
  const id = one.next('看板', 1, state)
  expect(id).toMatch(/^[0-9a-f]{32}$/)
  expect(one.next('看板', 1, state)).toBe(id)
  expect(one.next('看板', 2, state)).not.toBe(id)
  expect(one.next('看板', 1, { ...state })).not.toBe(id)
  expect(new WidgetBatches().next('看板', 1, state)).not.toBe(id)
})
