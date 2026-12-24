import { useState, useEffect } from 'react'
import { Button } from '@heroui/react'
import { ArrowRight, Database, Layers, Network } from 'lucide-react'
import { api } from '../../lib/api'
import { neighbors, type Neighborhood } from '../../lib/intelligence'

export function MetricGraph({ metric, open }: { metric: string; open: (key: string) => void }) {
  const [graph, setGraph] = useState<Neighborhood | null>(null)
  const [selected, setSelected] = useState('metric:' + metric)
  const [error, setError] = useState('')
  useEffect(() => {
    let live = true
    api.intelligence.graph(metric, 2).then(
      (x) => {
        if (live) setGraph(x)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [metric])
  if (error) return <p role="alert">{error}</p>
  if (!graph) return <p role="status">读取指标关系…</p>
  const root = graph.nodes.find((n) => n.id === graph.root)
  const direct = neighbors(graph, graph.root)
  const related = neighbors(graph, selected).filter((n) => n.node.id !== graph.root)
  return (
    <section
      aria-label="指标关系图谱"
      className="mt-4 rounded-xl border border-border bg-surface p-5 text-sm"
    >
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <h3 className="font-semibold">两层关系 · {root?.name}</h3>
        <span className="text-xs text-muted">
          {graph.nodes.length} 个节点 · {graph.edges.length} 条关系 ·{' '}
          {graph.engine === 'neo4j' ? 'Neo4j' : '本地语义模型'}
          {graph.degraded ? '（已降级）' : ''}
        </span>
      </div>
      <div className="grid min-w-0 items-start gap-4 lg:grid-cols-[1fr_1.5fr_1.5fr]">
        <div className="flex min-w-0 items-center gap-2 rounded-xl border border-[var(--bi-teal)] bg-[var(--bi-teal-soft)] px-4 py-4">
          <Network size={18} aria-hidden="true" />
          <span className="break-all font-semibold">{root?.name}</span>
        </div>
        <div className="flex flex-col gap-2">
          {direct.map(({ node, label }) => (
            <button
              type="button"
              key={label + node.id}
              aria-pressed={selected === node.id}
              className={
                'flex min-w-0 cursor-pointer items-center gap-2 rounded-lg border px-3 py-2.5 text-left ' +
                (selected === node.id
                  ? 'border-foreground bg-surface-secondary'
                  : 'border-border hover:bg-surface-secondary')
              }
              onClick={() => setSelected(node.id)}
            >
              <span className="shrink-0 text-xs text-muted">{label}</span>
              {node.type === 'dataset' ? <Database size={14} /> : <Layers size={14} />}
              <span className="break-all">{node.name}</span>
              <ArrowRight className="ml-auto shrink-0" size={14} />
            </button>
          ))}
          {!direct.length && <p>暂无可见关系</p>}
        </div>
        <div className="rounded-xl bg-surface-secondary p-4">
          {selected === graph.root ? (
            <p className="text-muted">选择一项关系，查看关联指标或上下级维度。</p>
          ) : (
            <>
              <h4 className="mb-2 font-medium">
                {graph.nodes.find((x) => x.id === selected)?.name}
              </h4>
              {selected.startsWith('metric:') && (
                <Button size="sm" onPress={() => open(selected.slice(7))}>
                  查看指标
                </Button>
              )}
              {related.map(({ node, label }) => (
                <div
                  key={label + node.id}
                  className="flex flex-wrap items-center justify-between gap-2 border-b border-separator py-2"
                >
                  <span className="text-xs text-muted">{label}</span>
                  {node.type === 'metric' ? (
                    <button className="bi-link-btn" type="button" onClick={() => open(node.key)}>
                      {node.name}
                    </button>
                  ) : (
                    <span>{node.name}</span>
                  )}
                </div>
              ))}
              {!related.length && <p className="text-xs text-muted">暂无其他可见关联</p>}
            </>
          )}
        </div>
      </div>
    </section>
  )
}
