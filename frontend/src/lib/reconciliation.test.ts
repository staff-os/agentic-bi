import { it, expect } from 'vitest'
import { reconcileSummary, requestKey, type ReconciliationRun } from './reconciliation'
import { describeFilter } from './evidence'

it('总计相同仍然列出分组差异', () => {
  const r: ReconciliationRun = {
    id: 'a',
    specId: 's',
    rev: 1,
    attempt: 1,
    state: 'MISMATCH',
    details: [],
    createdAt: '',
    counts: {
      matched: 0,
      different: 2,
      missingActual: 0,
      missingControl: 0,
      unknown: 0,
      totalMatches: true,
      complete: true,
    },
  }
  expect(reconcileSummary(r)).toContain('总计相同')
  expect(reconcileSummary(r)).toContain('金额不同 2')
  expect(requestKey()).not.toBe(requestKey())
})
it('重算展示完整的组合条件', () => {
  expect(
    describeFilter(
      {
        and: [
          { field: 'area', op: 'eq', value: '华东' },
          {
            or: [
              { field: 'a', op: 'gt', value: 1 },
              { field: 'b', op: 'lt', value: 2 },
            ],
          },
        ],
      },
      new Map([['area', '区域']]),
    ),
  ).toBe('（区域 等于 华东 且 （a 大于 1 或 b 小于 2））')
})
