import { BiDialog } from './ui'
import { GraphRelations } from './GraphRelations'
import { useEffect, useId, useRef, useState } from 'react'
import { impactNames, type ImpactNetwork } from '../lib/impact'
import { layoutImpact, traceImpact } from '../lib/impactGraph'

const currentAnchorLabels: Record<string, string> = {
  metric: '当前指标',
  dataset: '当前数据集',
  field: '当前字段',
}

export function ImpactGraph({
  current,
  draft,
  anchorId,
}: {
  current: ImpactNetwork
  draft?: ImpactNetwork | null
  anchorId?: string
}) {
  const [before, setBefore] = useState(false)
  const graph = draft && !before ? draft : current
  if (!draft && !current.nodes.length) return null
  return (
    <section className="bi-network" aria-label="依赖关系图">
      <div className="bi-impact-head">
        <strong>依赖关系图</strong>
        {draft && (
          <div className="bi-impact-switch" role="group" aria-label="关系图版本">
            <button type="button" aria-pressed={before} onClick={() => setBefore(true)}>
              变更前
            </button>
            <button type="button" aria-pressed={!before} onClick={() => setBefore(false)}>
              变更后
            </button>
          </div>
        )}
      </div>
      {graph.nodes.length ? (
        <NetworkView key={String(before)} graph={graph} anchorId={anchorId} />
      ) : (
        <p className="muted">此版本没有可见的变更路径。</p>
      )}
    </section>
  )
}

const pageSize = 60

function NetworkView({ graph, anchorId }: { graph: ImpactNetwork; anchorId?: string }) {
  const [full, setFull] = useState(false)
  const marker = useId()
  const canvas = useRef<HTMLDivElement>(null)
  const [selected, setSelected] = useState('')
  const [page, setPage] = useState(0)
  const nodes = new Map(graph.nodes.map((node) => [node.id, node]))
  const focus = nodes.get(selected)
  const { routes, upstream, downstream } = traceImpact(graph, selected)
  const { points, edges, height, width } = layoutImpact(
    routes.slice(page * pageSize, (page + 1) * pageSize),
  )
  const pages = Math.ceil(routes.length / pageSize)
  const hasAnchor = Boolean(anchorId && points.has(anchorId))

  // Center the current resource node inside the scroll viewport when the graph overflows,
  // without stealing keyboard focus or filtering routes.
  useEffect(() => {
    if (!hasAnchor || selected) return
    const frame = requestAnimationFrame(() => {
      const area = canvas.current
      if (!area) return
      const button = area.querySelector<HTMLButtonElement>('[data-current="true"]')
      if (!button) return
      const nextLeft =
        area.scrollWidth > area.clientWidth
          ? Math.max(0, button.offsetLeft - area.clientWidth / 2 + button.offsetWidth / 2)
          : 0
      const nextTop =
        area.scrollHeight > area.clientHeight
          ? Math.max(0, button.offsetTop - area.clientHeight / 2 + button.offsetHeight / 2)
          : 0
      area.scrollTo(nextLeft, nextTop)
    })
    return () => cancelAnimationFrame(frame)
  }, [anchorId, full, graph, hasAnchor, selected])
  function select(id: string, nextPage = 0) {
    setSelected(id)
    setPage(nextPage)
    requestAnimationFrame(() => {
      const area = canvas.current
      if (!area) return
      const button = area.querySelector<HTMLButtonElement>('[aria-pressed="true"]')
      area.scrollTo(
        button ? button.offsetLeft - area.clientWidth / 2 + 68 : 0,
        button ? button.offsetTop - area.clientHeight / 2 + 25 : 0,
      )
      button?.focus({ preventScroll: true })
    })
  }
  const body = (
    <>
      <div className="bi-impact-head">
        <span className="muted" role="status">
          {focus
            ? '已选中' + (impactNames[focus.kind] ?? focus.kind) + ' · ' + focus.name
            : '从左向右查看依赖，点击节点追踪上下游'}
        </span>
        <div className="flex flex-wrap items-center gap-2">
          {!full && (
            <button type="button" onClick={() => setFull(true)}>
              全屏查看
            </button>
          )}
          {focus && (
            <button type="button" onClick={() => select('')}>
              查看全图
            </button>
          )}
        </div>
      </div>
      <div className="bi-network-scroll" ref={canvas}>
        <div style={{ width, height }} className="relative mx-auto">
          <svg width={width} height={height} aria-hidden="true">
            <defs>
              <marker id={marker} markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto">
                <path d="M0 0L6 3L0 6Z" fill="context-stroke" />
              </marker>
            </defs>
            {edges.map(({ parent, child, d }) => (
              <path
                key={parent + child}
                d={d}
                fill="none"
                stroke={focus ? 'var(--bi-teal)' : 'var(--muted)'}
                strokeWidth={focus ? 1.6 : 1.2}
                opacity={focus ? 0.85 : 0.5}
                markerEnd={`url(#${marker})`}
              />
            ))}
          </svg>
          {[...points].map(([id, pos]) => {
            const node = nodes.get(id)
            if (!node) return null
            const isCurrent = Boolean(anchorId && id === anchorId)
            const kind = impactNames[node.kind] ?? node.kind
            const caption = isCurrent ? (currentAnchorLabels[node.kind] ?? '当前' + kind) : kind
            return (
              <button
                key={id}
                type="button"
                className="bi-network-node"
                data-current={isCurrent ? 'true' : undefined}
                aria-pressed={selected === id}
                aria-label={kind + ' · ' + node.name}
                title={node.name}
                style={{ left: pos.x, top: pos.y - 26 }}
                onClick={() => select(selected === id ? '' : id)}
              >
                <span>{caption}</span>
                <strong>{node.name}</strong>
              </button>
            )
          })}
        </div>
      </div>
      {pages > 1 && (
        <div className="bi-impact-head">
          <button type="button" disabled={!page} onClick={() => select(selected, page - 1)}>
            上一组路径
          </button>
          <span className="bi-num">
            路径组 {page + 1} / {pages}
          </span>
          <button
            type="button"
            disabled={page + 1 >= pages}
            onClick={() => select(selected, page + 1)}
          >
            下一组路径
          </button>
        </div>
      )}
      {focus && (
        <GraphRelations
          upstream={upstream}
          downstream={downstream}
          select={select}
          describe={(id) => {
            const node = nodes.get(id)
            return node ? (impactNames[node.kind] ?? node.kind) + ' · ' + node.name : '未知节点'
          }}
        />
      )}
    </>
  )
  return full ? (
    <BiDialog fullscreen title="依赖关系图" onClose={() => setFull(false)}>
      <div className="bi-network bi-network-full">{body}</div>
    </BiDialog>
  ) : (
    body
  )
}
