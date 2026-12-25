import type { ChartThemeTokens } from './chartTheme'
import type { GraphNode, Neighborhood } from './intelligence'

export type MetricGraphLayout = 'force' | 'radial' | 'circular'
export type MetricGraphFilter = 'all' | GraphNode['type']

export const metricGraphTypeLabels: Record<GraphNode['type'], string> = {
  metric: '指标',
  dataset: '数据集',
  dimension: '维度',
}

const NODE_SYMBOLS: Record<GraphNode['type'], 'circle' | 'roundRect' | 'diamond'> = {
  metric: 'circle',
  dataset: 'roundRect',
  dimension: 'diamond',
}

const CATEGORY_INDEX: Record<GraphNode['type'], number> = {
  metric: 0,
  dataset: 1,
  dimension: 2,
}

/** Computes shortest-path hop distance from `graph.root` via undirected BFS. */
export function computeHops(graph: Neighborhood): Map<string, number> {
  const hops = new Map<string, number>()
  if (!graph.nodes.some((n) => n.id === graph.root)) return hops
  const adj = new Map<string, string[]>()
  const pushEdge = (from: string, to: string) => {
    const list = adj.get(from)
    if (list) list.push(to)
    else adj.set(from, [to])
  }
  for (const e of graph.edges) {
    pushEdge(e.source, e.target)
    pushEdge(e.target, e.source)
  }
  hops.set(graph.root, 0)
  const queue = [graph.root]
  for (let i = 0; i < queue.length; i++) {
    const cur = queue[i]
    if (!cur) continue
    const d = hops.get(cur) ?? 0
    for (const next of adj.get(cur) ?? []) {
      if (!hops.has(next)) {
        hops.set(next, d + 1)
        queue.push(next)
      }
    }
  }
  for (const n of graph.nodes) {
    if (!hops.has(n.id)) hops.set(n.id, 2)
  }
  return hops
}

/** Filters nodes by type while always retaining the center root node and valid edges. */
export function filterNeighborhood(graph: Neighborhood, filter: MetricGraphFilter): Neighborhood {
  if (filter === 'all') return graph
  const nodes = graph.nodes.filter((n) => n.id === graph.root || n.type === filter)
  const ids = new Set(nodes.map((n) => n.id))
  const edges = graph.edges.filter((e) => ids.has(e.source) && ids.has(e.target))
  return { ...graph, nodes, edges }
}

/** Computes deterministic concentric ring coordinates for the radial layout. */
export function radialPositions(graph: Neighborhood): Map<string, { x: number; y: number }> {
  const hops = computeHops(graph)
  const positions = new Map<string, { x: number; y: number }>()
  const typeOrder: Record<GraphNode['type'], number> = { dataset: 0, metric: 1, dimension: 2 }

  const ring1 = graph.nodes
    .filter((n) => n.id !== graph.root && (hops.get(n.id) ?? 2) === 1)
    .sort((a, b) => typeOrder[a.type] - typeOrder[b.type] || a.name.localeCompare(b.name))
  const ring2 = graph.nodes
    .filter((n) => n.id !== graph.root && (hops.get(n.id) ?? 2) >= 2)
    .sort((a, b) => typeOrder[a.type] - typeOrder[b.type] || a.name.localeCompare(b.name))

  positions.set(graph.root, { x: 0, y: 0 })

  const rx1 = ring1.length > 8 ? 220 : 185
  const ry1 = ring1.length > 8 ? 160 : 135
  const rx2 = ring2.length > 14 ? 390 : 330
  const ry2 = ring2.length > 14 ? 265 : 225
  const angle1 = new Map<string, number>()

  ring1.forEach((n, i) => {
    const a = (i / Math.max(1, ring1.length)) * Math.PI * 2 - Math.PI / 2
    angle1.set(n.id, a)
    positions.set(n.id, { x: Math.round(Math.cos(a) * rx1), y: Math.round(Math.sin(a) * ry1) })
  })

  // Sort hop-2 nodes near their connected hop-1 neighbor to reduce edge crossings.
  const preferredAngle = (id: string) => {
    for (const e of graph.edges) {
      const other = e.source === id ? e.target : e.target === id ? e.source : null
      const found = other ? angle1.get(other) : undefined
      if (found !== undefined) return found
    }
    return Math.PI
  }
  const orderedRing2 = [...ring2].sort(
    (a, b) => preferredAngle(a.id) - preferredAngle(b.id) || typeOrder[a.type] - typeOrder[b.type],
  )

  orderedRing2.forEach((n, i) => {
    const a = (i / Math.max(1, orderedRing2.length)) * Math.PI * 2 - Math.PI / 2
    positions.set(n.id, { x: Math.round(Math.cos(a) * rx2), y: Math.round(Math.sin(a) * ry2) })
  })

  return positions
}

/** Collects adjacent node IDs and edge indices for the given focal node. */
export function adjacencyOf(graph: Neighborhood, focusId: string) {
  const nodes = new Set<string>()
  const edges = new Set<number>()
  if (!focusId) return { nodes, edges }
  nodes.add(focusId)
  graph.edges.forEach((e, idx) => {
    if (e.source === focusId || e.target === focusId) {
      nodes.add(e.source)
      nodes.add(e.target)
      edges.add(idx)
    }
  })
  return { nodes, edges }
}

function escapeHtml(text: string): string {
  return text
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
}

/** Builds an ECharts Graph option synced with the active Monochrome Graphite / portal theme. */
export function buildMetricGraphOption(
  graph: Neighborhood,
  {
    layout,
    selected,
    tokens,
    zoom = 1,
  }: {
    layout: MetricGraphLayout
    selected: string
    tokens: ChartThemeTokens
    zoom?: number
  },
) {
  const hops = computeHops(graph)
  // Provide deterministic initial coordinates for both radial and force layouts:
  // in ECharts 6 force layout, a `fixed: true` node without x/y produces NaN coordinates
  // and causes the entire graph canvas to render blank.
  const initialPositions = layout === 'circular' ? null : radialPositions(graph)
  const focus = selected && graph.nodes.some((n) => n.id === selected) ? selected : graph.root
  const adj = adjacencyOf(graph, focus)
  const hasFocus = Boolean(focus && graph.nodes.some((n) => n.id === focus))

  // Palette mapping: metric -> semantic teal (palette[1]), dataset -> primary ink (palette[0]), dimension -> muted graphite (palette[2])
  const typeColors: Record<GraphNode['type'], string> = {
    metric: tokens.palette[1] ?? '#0f766e',
    dataset: tokens.palette[0] ?? '#18181b',
    dimension: tokens.palette[2] ?? '#52525b',
  }
  const accentColor = tokens.palette[1] ?? '#0f766e'

  const nodeById = new Map(graph.nodes.map((n) => [n.id, n]))

  const data = graph.nodes.map((n) => {
    const isRoot = n.id === graph.root
    const isSelected = n.id === focus
    const isRelated = !hasFocus || adj.nodes.has(n.id)
    const hop = hops.get(n.id) ?? 2
    const baseColor = typeColors[n.type]
    const pos = initialPositions?.get(n.id)
    const size = isRoot ? 38 : hop === 1 ? 28 : 22

    return {
      id: n.id,
      name: n.name,
      nodeType: n.type,
      nodeKey: n.key,
      hop,
      category: CATEGORY_INDEX[n.type],
      symbol: NODE_SYMBOLS[n.type],
      symbolSize: size,
      ...(pos ? { x: pos.x, y: pos.y } : {}),
      fixed: layout === 'force' && isRoot,
      itemStyle: {
        color: isRoot || isSelected ? baseColor : tokens.pieBorder,
        borderColor: isSelected ? accentColor : baseColor,
        borderWidth: isSelected ? 3 : isRoot ? 2.5 : 1.8,
        opacity: isRelated ? 1 : 0.38,
        shadowBlur: isSelected || isRoot ? 14 : 0,
        shadowColor: isSelected || isRoot ? 'rgba(15, 118, 110, 0.28)' : 'transparent',
      },
      label: {
        show: isRelated || layout !== 'force',
        position: 'bottom' as const,
        distance: 8,
        color: isRelated ? tokens.text : tokens.muted,
        fontSize: isRoot || isSelected ? 13 : isRelated ? 12 : 11,
        fontWeight: isRoot || isSelected ? 600 : 400,
        opacity: isRelated ? 1 : 0.55,
        textBorderColor: tokens.pieBorder,
        textBorderWidth: 3,
      },
    }
  })

  const links = graph.edges.map((e, idx) => {
    const isRelated = !hasFocus || adj.edges.has(idx)
    const isHighlighted = hasFocus
      ? adj.edges.has(idx)
      : e.source === graph.root || e.target === graph.root

    return {
      source: e.source,
      target: e.target,
      relation: e.relation,
      value: e.relation,
      lineStyle: {
        color: isHighlighted ? accentColor : tokens.muted,
        width: isHighlighted ? 2.2 : 1.1,
        opacity: isRelated ? (isHighlighted ? 0.9 : 0.45) : 0.16,
        curveness: layout === 'circular' ? 0.22 : 0.08,
      },
      label: {
        // Keep edges uncluttered by default; show relation pills on hover or when drilling into a non-root node.
        show: Boolean(
          hasFocus && focus !== graph.root && adj.edges.has(idx) && adj.edges.size <= 8,
        ),
        formatter: e.relation,
        fontSize: 11,
        color: isHighlighted ? accentColor : tokens.muted,
        backgroundColor: tokens.tooltipBg,
        borderColor: isHighlighted ? accentColor : tokens.tooltipBorder,
        borderWidth: 1,
        borderRadius: 4,
        padding: [2, 5],
      },
    }
  })

  return {
    tooltip: {
      trigger: 'item' as const,
      backgroundColor: tokens.tooltipBg,
      borderColor: tokens.tooltipBorder,
      borderWidth: 1,
      padding: [8, 12],
      textStyle: { color: tokens.text, fontSize: 12 },
      extraCssText: `border-radius: 10px; box-shadow: ${tokens.tooltipShadow};`,
      formatter: (params: {
        dataType?: string
        data?: {
          id?: string
          name?: string
          nodeType?: GraphNode['type']
          hop?: number
          source?: string
          target?: string
          relation?: string
        }
      }) => {
        if (params.dataType === 'edge' && params.data) {
          const s = nodeById.get(params.data.source ?? '')?.name ?? params.data.source ?? ''
          const t = nodeById.get(params.data.target ?? '')?.name ?? params.data.target ?? ''
          return `<div><strong>${escapeHtml(s)}</strong> → <strong>${escapeHtml(t)}</strong></div><div style="color:${tokens.muted};margin-top:2px">关系：${escapeHtml(params.data.relation ?? '')}</div>`
        }
        const d = params.data
        if (!d?.name) return ''
        const kind = d.nodeType ? metricGraphTypeLabels[d.nodeType] : ''
        const hopText = d.hop === 0 ? '中心指标' : d.hop === 1 ? '一跳直接关系' : '二跳关联节点'
        return `<div><strong>${escapeHtml(d.name)}</strong></div><div style="color:${tokens.muted};margin-top:2px">${escapeHtml(kind)} · ${hopText}</div>`
      },
    },
    series: [
      {
        type: 'graph' as const,
        layout: layout === 'radial' ? ('none' as const) : layout,
        roam: true,
        scaleLimit: { min: 0.4, max: 3 },
        zoom,
        draggable: true,
        edgeSymbol: ['none', 'arrow'],
        edgeSymbolSize: [4, 7],
        labelLayout: { hideOverlap: true },
        categories: [
          { name: '指标', itemStyle: { color: typeColors.metric } },
          { name: '数据集', itemStyle: { color: typeColors.dataset } },
          { name: '维度', itemStyle: { color: typeColors.dimension } },
        ],
        ...(layout === 'force'
          ? {
              force: {
                repulsion: 1200,
                gravity: 0.04,
                edgeLength: [155, 240],
                friction: 0.6,
                layoutAnimation: false,
              },
            }
          : {}),
        ...(layout === 'circular'
          ? {
              circular: { rotateLabel: false },
            }
          : {}),
        emphasis: {
          focus: 'adjacency' as const,
          label: { show: true },
          lineStyle: { width: 2.4, opacity: 1 },
          edgeLabel: { show: true },
        },
        data,
        links,
      },
    ],
  }
}
