import type { ImpactNetwork } from './impact'

// 只沿服务端核验过的整条路径追踪，不能在共享看板处把不同图表和订阅串在一起。
export function traceImpact(network: ImpactNetwork, selected: string) {
  const upstream = new Set<string>()
  const downstream = new Set<string>()
  const routes = network.routes.filter((route) => {
    if (!selected) return true
    const index = route.indexOf(selected)
    if (index < 0) return false
    route.slice(0, index).forEach((id) => upstream.add(id))
    route.slice(index + 1).forEach((id) => downstream.add(id))
    return true
  })
  return { routes, upstream, downstream }
}

export function layoutImpact(routes: string[][]) {
  const levels = new Map<string, number>()
  const outgoing = new Map<string, Set<string>>()
  const degrees = new Map<string, number>()
  for (const route of routes) {
    route.forEach((id, i) => {
      if (!levels.has(id)) levels.set(id, 0)
      const parent = route[i - 1]
      if (!parent) return
      const children = outgoing.get(parent) ?? new Set<string>()
      if (children.has(id)) return
      children.add(id)
      outgoing.set(parent, children)
      degrees.set(id, (degrees.get(id) ?? 0) + 1)
    })
  }
  // 一个资产可能同时引用字段和指标，放在所有输入的右边。
  const queue = [...levels.keys()].filter((id) => !degrees.get(id))
  for (const id of queue) {
    for (const child of outgoing.get(id) ?? []) {
      levels.set(child, Math.max(levels.get(child) ?? 0, (levels.get(id) ?? 0) + 1))
      degrees.set(child, (degrees.get(child) ?? 1) - 1)
      if (!degrees.get(child)) queue.push(child)
    }
  }
  const columns: string[][] = []
  for (const [id, level] of levels) (columns[level] ??= []).push(id)
  const height = Math.max(1, ...columns.map((col) => col.length)) * 68 + 24
  const points = new Map(
    columns.flatMap((col, i) =>
      col.map(
        (id, j) =>
          [
            id,
            {
              x: i * 164 + 12,
              y: 12 + ((height - 24) * (j + 0.5)) / col.length,
            },
          ] as const,
      ),
    ),
  )
  const edges = [...outgoing].flatMap(([parent, children]) =>
    [...children].map((child) => {
      const from = points.get(parent)
      const to = points.get(child)
      if (!from || !to) throw new Error('依赖路径中缺少节点')
      const x = from.x + 136
      const d =
        to.x - x > 50
          ? `M${x} ${from.y} h14 V8 H${to.x - 15} V${to.y} H${to.x - 3}`
          : `M${x} ${from.y} C${x + 14} ${from.y} ${to.x - 14} ${to.y} ${to.x - 3} ${to.y}`
      return { parent, child, d }
    }),
  )
  return { points, edges, height, width: columns.length * 164 - 4 }
}
