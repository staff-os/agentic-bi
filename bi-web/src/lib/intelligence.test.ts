import { it, expect } from 'vitest'
import { neighbors, plotSeries, type Neighborhood, type SeriesResult } from './intelligence'

it('按选中节点展示直接关系和反向引用', () => {
  const graph: Neighborhood = {
    engine: 'local',
    degraded: false,
    root: 'metric:gmv',
    nodes: [
      { id: 'metric:gmv', key: 'gmv', type: 'metric', name: '成交额' },
      { id: 'metric:aov', key: 'aov', type: 'metric', name: '客单价' },
      { id: 'dimension:area', key: 'area', type: 'dimension', name: '大区' },
    ],
    edges: [
      { source: 'metric:aov', target: 'metric:gmv', relation: '依赖' },
      { source: 'metric:gmv', target: 'dimension:area', relation: '可分组' },
      { source: 'metric:gmv', target: 'hidden', relation: '依赖' },
    ],
  }
  expect(neighbors(graph, graph.root).map((n) => n.label)).toEqual(['被依赖', '可分组'])
  expect(neighbors(graph, 'dimension:area')[0]?.label).toBe('关联指标')
  expect(neighbors(graph, 'metric:aov')[0]?.node.name).toBe('成交额')
})

it('平稳序列不会除零，预测线与历史线的端点相接', () => {
  const data: SeriesResult = {
    metric: 'm',
    grain: 'day',
    dates: ['a', 'b'],
    values: [0, 0],
    future: ['c'],
    analysis: {
      method: 'last',
      mae: 0,
      holdout: 3,
      candidates: { last: 0 },
      forecast: [{ value: 0, low: 0, high: 0 }],
      anomalies: [],
      test: { before: 0, after: 0, difference: 0, pValue: 1, trials: 70, exact: true, split: 4 },
    },
  }
  const plot = plotSeries(data)
  expect(plot.projected.split(' ')[0]).toBe(plot.history.split(' ').at(-1))
  expect(plot.band).not.toMatch(/NaN|Infinity/)
  expect(plot.x(2)).toBe(584)
  expect(plot.y(0)).toBeCloseTo(90)
})
