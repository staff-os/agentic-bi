import { fieldRoleMeta } from './lineage'
import type { FieldTrace, MetricTrace } from './types'

export type TraceNode = {
  id: string
  label: string
  caption: string
  detail: string
  parents: string[]
  level: number
}

export function fieldRule(field: FieldTrace, technical: boolean) {
  if (!technical && field.role === 'METRIC') return field.operation || '指标度量'
  return field.rule
}

// 每次只构建一次编译的图，避免不同步骤的同名字段或口径互相串连。
export function fieldGraph(fields: FieldTrace[], metrics: MetricTrace[], technical: boolean) {
  const nodes = new Map<string, TraceNode>()
  const targets = new Map<string, string[]>()
  const add = (
    id: string,
    label: string,
    caption: string,
    detail: string,
    parents: string[] = [],
  ) => {
    if (!nodes.has(id)) nodes.set(id, { id, label, caption, detail, parents, level: 0 })
    return id
  }
  fields.forEach((f, index) => {
    const fieldId = (key: string) => JSON.stringify([f.dataset, key])
    const inputs = f.inputs ?? []
    const source = (
      key: string,
      name: string,
      trace: Pick<FieldTrace, 'table' | 'column' | 'calculated' | 'joinInfo'>,
    ) => {
      const physical = trace.calculated
        ? trace.column
        : [trace.table, trace.column].filter(Boolean).join('.')
      const caption =
        technical && physical ? (trace.joinInfo ? '关联 · ' : '') + physical : f.datasetName
      const detail = [
        f.datasetName,
        name,
        trace.calculated && '计算字段',
        technical && physical,
        technical && trace.joinInfo,
      ]
        .filter(Boolean)
        .join(' · ')
      return add(
        fieldId(key),
        name,
        caption,
        detail,
        inputs.filter((i) => i.parent === key).map((i) => fieldId(i.key)),
      )
    }
    for (const i of inputs) source(i.key, i.name, i)
    const origin = source(f.fieldKey, f.fieldName, f)
    const role = fieldRoleMeta(f.role).label
    const rule = fieldRule(f, technical)
    const action = add(
      'rule:' + index,
      f.masked ? role + ' · 已脱敏' : f.operation || role,
      f.operation ? role : rule,
      [f.fieldName, role, f.masked ? '已脱敏' : null, rule].filter(Boolean).join(' · '),
      [origin],
    )
    for (const key of f.metricKeys ?? []) {
      const list = targets.get(key) ?? []
      list.push(action)
      targets.set(key, list)
    }
  })
  for (const m of metrics) {
    const parents = [...(targets.get(m.key) ?? []), ...(m.inputs ?? []).map((k) => 'metric:' + k)]
    const kind =
      m.role === 'DERIVED' ? '查询计算' : m.role === 'COMPONENT' ? '组成指标' : '查询指标'
    add(
      'metric:' + m.key,
      m.name,
      kind,
      [m.name, m.summary, technical && m.formula].filter(Boolean).join(' · '),
      parents,
    )
  }
  const visiting = new Set<string>()
  const done = new Set<string>()
  function depth(n: TraceNode): number {
    if (done.has(n.id)) return n.level
    visiting.add(n.id)
    n.parents = n.parents.filter((id) => nodes.has(id) && !visiting.has(id))
    for (const id of n.parents) {
      const parent = nodes.get(id)
      if (parent) n.level = Math.max(n.level, depth(parent) + 1)
    }
    visiting.delete(n.id)
    done.add(n.id)
    return n.level
  }
  for (const n of nodes.values()) depth(n)
  return [...nodes.values()]
}

// 分别向上、向下遍历。不能从共同结果折返到无关的兄弟节点。
export function tracePath(nodes: TraceNode[], id: string) {
  const { upstream, downstream } = fieldRelations(nodes, id)
  return new Set([id, ...upstream, ...downstream])
}

export function fieldRelations(nodes: TraceNode[], id: string) {
  const sources = new Set<string>()
  const consumers = new Set<string>()
  for (const upstream of [true, false]) {
    const queue = [id]
    const seen = new Set(queue)
    for (const current of queue) {
      const next = upstream
        ? (nodes.find((n) => n.id === current)?.parents ?? [])
        : nodes.filter((n) => n.parents.includes(current)).map((n) => n.id)
      for (const key of next)
        if (!seen.has(key)) {
          queue.push(key)
          seen.add(key)
          if (upstream) sources.add(key)
          else consumers.add(key)
        }
    }
  }
  return { upstream: sources, downstream: consumers }
}
