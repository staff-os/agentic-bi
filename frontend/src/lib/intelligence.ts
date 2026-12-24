import type { LayoutFilter } from './analysis'

export interface MetricMatch {
  key: string
  name: string
  description: string
  reason: string
  score: number
}
export interface Matches {
  items: MetricMatch[]
  engine: string
  degraded: boolean
}
export interface GraphNode {
  id: string
  type: 'metric' | 'dataset' | 'dimension'
  key: string
  name: string
}
export interface Neighborhood {
  root: string
  engine: string
  degraded: boolean
  nodes: GraphNode[]
  edges: { source: string; target: string; relation: string }[]
}

export function neighbors(graph: Neighborhood, root: string) {
  const nodes = new Map(graph.nodes.map((x) => [x.id, x]))
  return graph.edges.flatMap((edge) => {
    if (edge.source !== root && edge.target !== root) return []
    const direct = edge.source === root
    const node = nodes.get(direct ? edge.target : edge.source)
    if (!node) return []
    return [
      {
        node,
        label: direct
          ? edge.relation
          : edge.relation === '依赖'
            ? '被依赖'
            : edge.relation === '上级维度'
              ? '下级维度'
              : '关联指标',
      },
    ]
  })
}
export interface SeriesRequest {
  metric: string
  grain: string
  history: number
  horizon: number
  filters: LayoutFilter[]
}
export interface SeriesResult {
  metric: string
  grain: string
  dates: string[]
  values: number[]
  future: string[]
  analysis: {
    method: string
    mae: number
    holdout: number
    candidates: Record<string, number>
    forecast: { value: number; low: number; high: number }[]
    anomalies: { index: number; actual: number; baseline: number; score: number }[]
    test: {
      before: number
      after: number
      difference: number
      pValue: number
      exact: boolean
      trials: number
      split: number
    }
  }
}
export const methodLabels: Record<string, string> = {
  last: '末值延续',
  linear: '线性趋势',
  seasonal: '季节重复',
}

export function plotSeries(data: SeriesResult) {
  const {
    values,
    analysis: { forecast },
  } = data
  const all = [...values, ...forecast.flatMap((f) => [f.low, f.high])]
  const min = Math.min(...all),
    max = Math.max(...all)
  const pad = Math.max((max - min) * 0.12, Math.abs(max) * 0.01, 0.000001)
  const x = (i: number) => 16 + (568 * i) / (values.length + forecast.length - 1)
  const y = (v: number) => 16 + (148 * (max + pad - v)) / (max - min + 2 * pad)
  const future = (key: 'value' | 'low' | 'high') =>
    forecast.map((v, i) => [x(i + values.length), y(v[key])].join(','))
  const past = values.map((v, i) => [x(i), y(v)].join(','))
  return {
    x,
    y,
    history: past.join(' '),
    projected: [past.at(-1), ...future('value')].join(' '),
    band: [past.at(-1), ...future('high'), ...future('low').reverse()].join(' '),
  }
}
