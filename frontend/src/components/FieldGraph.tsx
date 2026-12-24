import { useId } from 'react'
import { GraphRelations } from './GraphRelations'
import { fieldGraph, fieldRelations } from '../lib/fieldGraph'
import type { FieldTrace, MetricTrace } from '../lib/types'

export function FieldGraph({
  fields,
  metrics,
  technical,
  fullscreen,
  selected,
  select,
}: {
  fields: FieldTrace[]
  metrics: MetricTrace[]
  technical: boolean
  fullscreen: boolean
  selected: string
  select: (id: string) => void
}) {
  const marker = useId()
  const nodes = fieldGraph(fields, metrics, technical)
  const focus = nodes.find((n) => n.id === selected)
  const relations = focus ? fieldRelations(nodes, focus.id) : null
  const path = relations
    ? new Set([selected, ...relations.upstream, ...relations.downstream])
    : null
  const levels = Array.from({ length: Math.max(...nodes.map((n) => n.level)) + 1 }, (_, i) =>
    nodes.filter((n) => n.level === i),
  )
  const rows = Math.max(...levels.map((l) => l.length))
  const height = rows * 70
  const width = levels.length * 166 - 38
  const points = levels.flatMap((level, i) =>
    level.map((n, j) => ({ ...n, x: i * 166, y: (height * (j + 0.5)) / level.length })),
  )
  const positions = new Map(points.map((p) => [p.id, p]))
  const percent = (x: number) => (100 * x) / width + '%'
  return (
    <div className="min-w-0 rounded-xl border border-separator bg-background text-xs">
      <div className="flex items-center justify-between gap-2 border-b border-separator px-3 py-2 text-muted">
        <span>从左向右读 · 选择节点查看上下游</span>
        {focus && (
          <button
            type="button"
            className="shrink-0 cursor-pointer text-foreground underline"
            onClick={() => select('')}
          >
            清除选择
          </button>
        )}
      </div>
      <div
        className={`overflow-auto p-3 ${fullscreen ? 'max-h-[65dvh]' : 'max-h-[420px]'}`}
        role="region"
        aria-label="字段血缘图"
      >
        <div
          className="relative mx-auto"
          style={{ height, minWidth: width, maxWidth: width * 1.45 }}
        >
          <svg
            aria-hidden="true"
            className="absolute inset-0 h-full w-full"
            viewBox={`0 0 ${width} ${height}`}
            preserveAspectRatio="none"
          >
            <defs>
              <marker id={marker} markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto">
                <path d="M0 0L6 3L0 6Z" fill="context-stroke" />
              </marker>
            </defs>
            {points.flatMap((to) =>
              to.parents.map((id) => {
                const from = positions.get(id)
                if (!from) return null
                const active = path?.has(id) && path.has(to.id)
                const x = from.x + 128
                return (
                  <path
                    key={JSON.stringify([id, to.id])}
                    d={
                      to.level - from.level > 1
                        ? `M${x} ${from.y} h12 V3 H${to.x - 12} V${to.y} H${to.x - 2}`
                        : `M${x} ${from.y} C${x + 22} ${from.y} ${to.x - 22} ${to.y} ${to.x - 2} ${to.y}`
                    }
                    stroke={active ? 'var(--bi-teal)' : 'var(--muted)'}
                    strokeWidth={active ? 1.8 : 1}
                    opacity={active ? 1 : path ? 0.16 : 0.6}
                    fill="none"
                    markerEnd={`url(#${marker})`}
                  />
                )
              }),
            )}
          </svg>
          {points.map((n) => {
            const active = path?.has(n.id)
            const upstream = n.parents.map((id) => positions.get(id)?.label).join('、')
            return (
              <button
                key={n.id}
                type="button"
                aria-pressed={n.id === selected}
                aria-label={[n.label, n.caption, upstream && '来自' + upstream]
                  .filter(Boolean)
                  .join('，')}
                title={n.detail}
                style={{ top: n.y - 27, left: percent(n.x), width: percent(128) }}
                onClick={() => select(selected === n.id ? '' : n.id)}
                className={`absolute flex h-[54px] cursor-pointer flex-col justify-center gap-0.5 rounded-lg border px-2.5 text-left hover:border-foreground focus-visible:outline-2 focus-visible:outline-offset-2 ${active ? 'border-[var(--bi-teal)] bg-[var(--bi-teal-soft)]' : 'border-border bg-surface'} ${selected === n.id ? 'ring-1 ring-[var(--bi-teal)]' : ''}`}
              >
                <span className="w-full truncate text-[11px] text-muted">{n.caption}</span>
                <span
                  className={`w-full truncate font-semibold ${active ? 'text-[var(--bi-teal)]' : 'text-foreground'}`}
                >
                  {n.label}
                </span>
              </button>
            )
          })}
        </div>
      </div>
      {relations && (
        <div className="p-3">
          <GraphRelations
            {...relations}
            select={select}
            describe={(id) => {
              const node = positions.get(id)
              return node ? node.caption + ' · ' + node.label : '未知节点'
            }}
          />
        </div>
      )}
      <div
        aria-live="polite"
        className="border-t border-separator px-3 py-2 leading-relaxed wrap-anywhere text-muted"
      >
        {focus?.detail ??
          (fields.some((f) => !f.metricKeys?.length)
            ? '部分字段缺少指标依赖，仅展示已记录的关系。'
            : '选择字段、规则或指标可查看详情。')}
      </div>
    </div>
  )
}
