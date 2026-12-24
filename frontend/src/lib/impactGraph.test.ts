import { expect, test } from 'vitest'
import { layoutImpact, traceImpact } from './impactGraph'

const routes = [
  ['ds', 'f1', 'metric', 'widget1', 'board', 'sub1'],
  ['ds', 'f2', 'widget2', 'board', 'sub2'],
  ['ds', 'f1', 'board'],
]
const network = { nodes: [], routes }

test('同一看板只沿实际订阅的图表追踪上下游', () => {
  const fromMetric = traceImpact(network, 'metric')
  expect([...fromMetric.upstream]).toEqual(['ds', 'f1'])
  expect([...fromMetric.downstream]).toEqual(['widget1', 'board', 'sub1'])
  expect(traceImpact(network, 'sub2').upstream.has('f1')).toBe(false)
  expect(traceImpact(network, 'board').downstream.size).toBe(2)
  expect(traceImpact(network, '').routes).toEqual(routes)
})

test('多条路径共用节点和连线，跨列引用仍按依赖方向排列', () => {
  const { points, edges } = layoutImpact(routes)
  expect(points.size).toBe(9)
  expect(edges).toHaveLength(10)
  for (const { parent, child } of edges)
    expect(points.get(parent)?.x).toBeLessThan(points.get(child)?.x ?? -1)
})
