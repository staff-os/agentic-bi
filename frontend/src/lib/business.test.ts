import { describe, expect, it } from 'vitest'
import { alignedPaths, commonGroups, type ObjectCard, type PathCard } from './business'
import type { AssetRef } from './ontology'

const ref = (id: string): AssetRef => ({ id, kind: 'OBJECT', revision: 1 })
const group = { key: 'area', name: '地区' }
const first: PathCard = {
  ref: { ...ref('r'), kind: 'RELATION' },
  label: '订单时',
  source: ref('orders'),
  target: ref('areas'),
  mode: 'AT_EVENT',
  precision: 'DATE',
  groups: [group],
}
const peer: ObjectCard = {
  ref: ref('payments'),
  label: '支付',
  key: 'paid',
  grain: '一笔',
  timeRole: '支付日',
  metrics: [],
  properties: [],
  groups: [group],
}
const next: PathCard = { ...first, ref: { ...first.ref, id: 'r2' }, source: peer.ref }

describe('多事实维度和历史归属', () => {
  it('只提供同一目标修订、相同时间模式和精度的可用路径', () => {
    const pool: PathCard[] = [
      first,
      next,
      { ...next, mode: 'AS_OF' },
      { ...next, precision: 'TIMESTAMP' },
      { ...next, source: { ...peer.ref, revision: 2 } },
      { ...next, target: ref('other') },
      { ...next, target: { ...first.target, revision: 2 } },
      { ...next, groups: [{ key: 'branch', name: '地区' }] },
    ]
    expect(alignedPaths(pool, first, peer)).toEqual([next])
  })
  it('不按显示名称对齐，也不以第一份数据的字段代替共同字段', () => {
    expect(commonGroups([peer, { ...peer, groups: [{ key: 'other', name: '地区' }] }])).toEqual([])
    expect(
      commonGroups([{ ...peer, groups: [group, { key: 'stage', name: '状态' }] }, peer]),
    ).toEqual([group])
  })
})
