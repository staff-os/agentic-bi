import { expect, test } from 'vitest'
import { groupImpact } from './impact'

test('同名资产按发布状态分组，多条路径不重复计算资产', () => {
  const item = { id: 'p', kind: 'dashboard', key: 'd', name: '交易', paths: ['直接', '间接'] }
  const groups = groupImpact([
    item,
    { ...item, kind: 'draft', id: 'd' },
    { ...item, id: 'p2', key: 'd2' },
  ])
  expect(groups.map(([kind, list]) => [kind, list.length])).toEqual([
    ['dashboard', 2],
    ['draft', 1],
  ])
  expect(groups[0]?.[1][0]?.paths).toEqual(['直接', '间接'])
})
