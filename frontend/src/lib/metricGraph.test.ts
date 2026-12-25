import { GraphChart } from 'echarts/charts'
import { TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import { describe, expect, it } from 'vitest'
import { chartTokens } from './chartTheme'
import type { Neighborhood } from './intelligence'
import {
  adjacencyOf,
  buildMetricGraphOption,
  computeHops,
  filterNeighborhood,
  radialPositions,
  type MetricGraphLayout,
} from './metricGraph'

echarts.use([GraphChart, TooltipComponent, SVGRenderer])

const sample: Neighborhood = {
  root: 'metric:gmv',
  engine: 'neo4j',
  degraded: false,
  nodes: [
    { id: 'metric:gmv', key: 'gmv', type: 'metric', name: 'GMV' },
    { id: 'dataset:trade', key: 'trade', type: 'dataset', name: '交易渠道日汇总' },
    { id: 'dimension:region', key: 'region', type: 'dimension', name: '大区' },
    { id: 'metric:order_cnt', key: 'order_cnt', type: 'metric', name: '订单数' },
    { id: 'dimension:city', key: 'city', type: 'dimension', name: '城市' },
  ],
  edges: [
    { source: 'metric:gmv', target: 'dataset:trade', relation: '取自' },
    { source: 'metric:gmv', target: 'dimension:region', relation: '可分组' },
    { source: 'metric:order_cnt', target: 'dataset:trade', relation: '取自' },
    { source: 'dimension:city', target: 'dimension:region', relation: '上级维度' },
  ],
}

describe('metricGraph', () => {
  it('computes hop distances from the root metric', () => {
    const hops = computeHops(sample)
    expect(hops.get('metric:gmv')).toBe(0)
    expect(hops.get('dataset:trade')).toBe(1)
    expect(hops.get('dimension:region')).toBe(1)
    expect(hops.get('metric:order_cnt')).toBe(2)
    expect(hops.get('dimension:city')).toBe(2)
  })

  it('filters by node type while keeping the root node and valid edges', () => {
    const dims = filterNeighborhood(sample, 'dimension')
    expect(dims.nodes.map((n) => n.id)).toEqual([
      'metric:gmv',
      'dimension:region',
      'dimension:city',
    ])
    expect(dims.edges).toHaveLength(2)
    expect(filterNeighborhood(sample, 'all')).toBe(sample)
  })

  it('places root at origin and separates hop-1 and hop-2 rings in radial layout', () => {
    const pos = radialPositions(sample)
    expect(pos.get('metric:gmv')).toEqual({ x: 0, y: 0 })
    const trade = pos.get('dataset:trade')
    const orders = pos.get('metric:order_cnt')
    expect(trade).toBeDefined()
    expect(orders).toBeDefined()
    const d1 = Math.hypot(trade?.x ?? 0, trade?.y ?? 0)
    const d2 = Math.hypot(orders?.x ?? 0, orders?.y ?? 0)
    expect(d1).toBeGreaterThan(100)
    expect(d2).toBeGreaterThan(d1)
  })

  it('highlights adjacent nodes and edges when a non-root node is selected', () => {
    const adj = adjacencyOf(sample, 'dataset:trade')
    expect([...adj.nodes].sort()).toEqual(['dataset:trade', 'metric:gmv', 'metric:order_cnt'])
    expect([...adj.edges]).toEqual([0, 2])

    const option = buildMetricGraphOption(sample, {
      layout: 'radial',
      selected: 'dataset:trade',
      tokens: chartTokens('light'),
    })
    const series = option.series[0]
    expect(series).toBeDefined()
    if (!series) return
    expect(series.layout).toBe('none')
    expect(series.data.find((d) => d.id === 'dataset:trade')?.itemStyle.opacity).toBe(1)
    expect(series.data.find((d) => d.id === 'dimension:city')?.itemStyle.opacity).toBeLessThan(0.5)
    expect(series.links[0]?.label.show).toBe(true)
    expect(series.links[3]?.label.show).toBe(false)
  })

  it('focuses the root metric and its direct neighbors by default while dimming hop-2 nodes', () => {
    const option = buildMetricGraphOption(sample, {
      layout: 'force',
      selected: sample.root,
      tokens: chartTokens('light'),
    })
    const series = option.series[0]
    expect(series).toBeDefined()
    if (!series) return
    expect(series.data.find((d) => d.id === 'metric:gmv')?.itemStyle.opacity).toBe(1)
    expect(series.data.find((d) => d.id === 'dataset:trade')?.itemStyle.opacity).toBe(1)
    expect(series.data.find((d) => d.id === 'dataset:trade')?.label.show).toBe(true)
    expect(series.data.find((d) => d.id === 'metric:order_cnt')?.itemStyle.opacity).toBeLessThan(
      0.5,
    )
    expect(series.data.find((d) => d.id === 'metric:order_cnt')?.label.show).toBe(false)
    expect(series.links[0]?.label.show).toBe(false)
    expect(series.links[2]?.label.show).toBe(false)
  })

  it('supports force and circular layouts across light and dark themes', () => {
    const forceOpt = buildMetricGraphOption(sample, {
      layout: 'force',
      selected: '',
      tokens: chartTokens('dark'),
    })
    expect(forceOpt.series[0]?.layout).toBe('force')
    expect(forceOpt.series[0]?.data.find((d) => d.id === 'metric:gmv')?.fixed).toBe(true)

    const circOpt = buildMetricGraphOption(sample, {
      layout: 'circular',
      selected: '',
      tokens: chartTokens('blue-nssa'),
    })
    expect(circOpt.series[0]?.layout).toBe('circular')
    expect(circOpt.series[0]?.links[0]?.lineStyle.curveness).toBeGreaterThan(0.15)
  })

  it('renders non-empty SVG primitives without NaN across force, radial, and circular layouts', () => {
    const layouts: MetricGraphLayout[] = ['force', 'radial', 'circular']
    for (const layout of layouts) {
      const chart = echarts.init(null, undefined, {
        renderer: 'svg',
        ssr: true,
        width: 800,
        height: 460,
      })
      try {
        chart.setOption(
          buildMetricGraphOption(sample, {
            layout,
            selected: sample.root,
            tokens: chartTokens('light'),
          }),
        )
        const svg = chart.renderToSVGString()
        expect(svg).not.toContain('NaN')
        expect((svg.match(/<path /g) ?? []).length).toBeGreaterThanOrEqual(sample.nodes.length)
        expect(svg).toContain('GMV')
      } finally {
        chart.dispose()
      }
    }
  })
})
