import { useEffect, useMemo, useRef, useState } from 'react'
import { Button } from '@heroui/react'
import { GraphChart } from 'echarts/charts'
import { TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import { ArrowRight, Database, Layers, Maximize2, Network, RotateCcw } from 'lucide-react'
import { api } from '../../lib/api'
import { chartTokens, currentTheme } from '../../lib/chartTheme'
import { neighbors, type GraphNode, type Neighborhood } from '../../lib/intelligence'
import {
  buildMetricGraphOption,
  computeHops,
  filterNeighborhood,
  metricGraphTypeLabels,
  type MetricGraphFilter,
  type MetricGraphLayout,
} from '../../lib/metricGraph'
import type { PortalTheme } from '../../lib/portal'
import { BiDialog } from '../ui'

echarts.use([GraphChart, TooltipComponent, SVGRenderer])

const LAYOUT_OPTIONS: { value: MetricGraphLayout; label: string }[] = [
  { value: 'radial', label: '中心辐射' },
  { value: 'force', label: '力导向' },
  { value: 'circular', label: '环形分布' },
]

const FILTER_OPTIONS: { value: MetricGraphFilter; label: string }[] = [
  { value: 'all', label: '全部' },
  { value: 'metric', label: '指标' },
  { value: 'dataset', label: '数据集' },
  { value: 'dimension', label: '维度' },
]

function NodeIcon({ type }: { type: GraphNode['type'] }) {
  if (type === 'dataset') return <Database size={14} aria-hidden="true" className="shrink-0" />
  if (type === 'dimension') return <Layers size={14} aria-hidden="true" className="shrink-0" />
  return <Network size={14} aria-hidden="true" className="shrink-0" />
}

function segmentButtonClass(active: boolean) {
  return (
    'cursor-pointer rounded-md px-2.5 py-1 text-xs font-medium transition-colors ' +
    (active
      ? 'bg-[var(--bi-teal-soft)] text-[var(--bi-teal)] ring-1 ring-[var(--bi-teal)]'
      : 'text-muted hover:text-foreground')
  )
}

function TopologyCanvas({
  graph,
  layout,
  selected,
  zoom,
  fullscreen,
  theme,
  onSelect,
}: {
  graph: Neighborhood
  layout: MetricGraphLayout
  selected: string
  zoom: number
  fullscreen: boolean
  theme: PortalTheme
  onSelect: (id: string) => void
}) {
  const ref = useRef<HTMLDivElement>(null)
  const selectRef = useRef(onSelect)

  useEffect(() => {
    selectRef.current = onSelect
  }, [onSelect])

  useEffect(() => {
    const el = ref.current
    if (!el) return
    const chart = echarts.init(el, undefined, { renderer: 'svg' })
    const tokens = chartTokens(theme)
    chart.setOption(buildMetricGraphOption(graph, { layout, selected, tokens, zoom }))

    chart.on('click', (params: { dataType?: string; data?: unknown }) => {
      if (params.dataType !== 'node' || !params.data || typeof params.data !== 'object') return
      const id = (params.data as { id?: unknown }).id
      if (typeof id === 'string') selectRef.current(id)
    })

    const resize = () => chart.resize()
    let ro: ResizeObserver | null = null
    if (typeof ResizeObserver !== 'undefined') {
      ro = new ResizeObserver(resize)
      ro.observe(el)
    }
    window.addEventListener('resize', resize)
    return () => {
      window.removeEventListener('resize', resize)
      ro?.disconnect()
      chart.dispose()
    }
  }, [graph, layout, selected, zoom, theme])

  return (
    <div
      ref={ref}
      className={fullscreen ? 'h-[68dvh] w-full' : 'h-[460px] w-full'}
      role="img"
      aria-label="指标关系拓扑图"
    />
  )
}

export function MetricGraph({ metric, open }: { metric: string; open: (key: string) => void }) {
  const [loaded, setLoaded] = useState<{ metric: string; data: Neighborhood } | null>(null)
  const [selected, setSelected] = useState('metric:' + metric)
  const [errorState, setErrorState] = useState<{ metric: string; message: string } | null>(null)
  const [layout, setLayout] = useState<MetricGraphLayout>('radial')
  const [filter, setFilter] = useState<MetricGraphFilter>('all')
  const [view, setView] = useState<'graph' | 'list'>('graph')
  const [zoom, setZoom] = useState(1)
  const [fullscreen, setFullscreen] = useState(false)
  const [theme, setTheme] = useState<PortalTheme>(() => currentTheme())

  useEffect(() => {
    if (typeof document === 'undefined' || typeof MutationObserver === 'undefined') return
    const sync = () => setTheme(currentTheme())
    const observer = new MutationObserver(sync)
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-theme', 'class'],
    })
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    let live = true
    api.intelligence.graph(metric, 2).then(
      (x) => {
        if (live) {
          setErrorState(null)
          setLoaded({ metric, data: x })
          setSelected(x.root)
          setFilter('all')
          setZoom(1)
        }
      },
      (e: Error) => {
        if (live) setErrorState({ metric, message: e.message })
      },
    )
    return () => {
      live = false
    }
  }, [metric])

  const graph = loaded?.metric === metric ? loaded.data : null
  const error = errorState?.metric === metric ? errorState.message : ''

  const filtered = useMemo(
    () => (graph ? filterNeighborhood(graph, filter) : null),
    [graph, filter],
  )
  const hops = useMemo(() => (graph ? computeHops(graph) : new Map<string, number>()), [graph])

  if (error) return <p role="alert">{error}</p>
  if (!graph || !filtered) return <p role="status">读取指标关系…</p>

  const currentGraph = graph
  const currentFiltered = filtered
  const root = currentGraph.nodes.find((n) => n.id === currentGraph.root)
  const activeId = currentFiltered.nodes.some((n) => n.id === selected)
    ? selected
    : currentGraph.root
  const activeNode = currentGraph.nodes.find((n) => n.id === activeId) ?? root
  const activeHop = hops.get(activeId) ?? 0
  const direct = neighbors(currentFiltered, currentGraph.root)
  const related =
    activeId === currentGraph.root
      ? direct
      : neighbors(currentFiltered, activeId).filter((n) => n.node.id !== currentGraph.root)
  const tokens = chartTokens(theme)

  function adjustZoom(delta: number) {
    setZoom((z) => Math.round(Math.max(0.5, Math.min(2.2, z + delta)) * 100) / 100)
  }

  function renderInspector() {
    return (
      <aside
        aria-label="节点关系详情"
        className="flex min-w-0 flex-col gap-3 rounded-xl border border-border bg-surface-secondary/50 p-4"
      >
        <div className="space-y-1.5 border-b border-separator pb-3">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
            <span className="inline-flex items-center gap-1 rounded-md border border-border bg-surface px-2 py-0.5">
              {activeNode && <NodeIcon type={activeNode.type} />}
              <span>{activeNode ? metricGraphTypeLabels[activeNode.type] : '指标'}</span>
            </span>
            <span className="bi-num">
              {activeHop === 0 ? '中心指标' : activeHop === 1 ? '一跳直接关系' : '二跳关联节点'}
            </span>
          </div>
          <h4 className="break-all text-sm font-semibold text-foreground">{activeNode?.name}</h4>
          <div className="flex flex-wrap items-center gap-2 pt-0.5">
            {activeId !== currentGraph.root && activeId.startsWith('metric:') && (
              <Button size="sm" onPress={() => open(activeId.slice(7))}>
                查看指标
              </Button>
            )}
            {activeId !== currentGraph.root && (
              <button
                type="button"
                className="bi-link-btn text-xs"
                onClick={() => setSelected(currentGraph.root)}
              >
                返回中心指标
              </button>
            )}
          </div>
        </div>

        <div className="flex min-h-0 flex-1 flex-col gap-2 overflow-y-auto pr-0.5 lg:max-h-[320px]">
          <div className="bi-num text-xs font-medium text-muted">
            {activeId === currentGraph.root ? '直接关系' : '关联节点'}（{related.length}）
          </div>
          {activeId === currentGraph.root ? (
            <div className="flex flex-col gap-1.5">
              {related.map(({ node, label }) => (
                <button
                  type="button"
                  key={label + node.id}
                  aria-pressed={activeId === node.id}
                  className="flex min-w-0 cursor-pointer items-center gap-2 rounded-lg border border-border bg-surface px-2.5 py-2 text-left text-xs hover:border-foreground hover:bg-surface-secondary"
                  onClick={() => setSelected(node.id)}
                >
                  <span className="shrink-0 text-muted">{label}</span>
                  <NodeIcon type={node.type} />
                  <span className="truncate font-medium text-foreground">{node.name}</span>
                  <ArrowRight className="ml-auto shrink-0 text-muted" size={13} />
                </button>
              ))}
              {!related.length && <p className="text-xs text-muted">暂无可见关系</p>}
            </div>
          ) : (
            <div className="flex flex-col">
              {related.map(({ node, label }) => (
                <div
                  key={label + node.id}
                  className="flex flex-wrap items-center justify-between gap-2 border-b border-separator py-2 text-xs last:border-b-0"
                >
                  <span className="text-muted">{label}</span>
                  {node.type === 'metric' ? (
                    <button className="bi-link-btn" type="button" onClick={() => open(node.key)}>
                      {node.name}
                    </button>
                  ) : (
                    <button
                      className="bi-link-btn"
                      type="button"
                      onClick={() => setSelected(node.id)}
                    >
                      {node.name}
                    </button>
                  )}
                </div>
              ))}
              {!related.length && <p className="text-xs text-muted">暂无其他可见关联</p>}
            </div>
          )}
        </div>
      </aside>
    )
  }

  function renderGraphWorkspace(isFullscreen: boolean) {
    return (
      <div className="grid min-w-0 items-stretch gap-4 lg:grid-cols-[minmax(0,1fr)_18.5rem]">
        <div className="relative min-w-0 overflow-hidden rounded-xl border border-border bg-background">
          <TopologyCanvas
            graph={currentFiltered}
            layout={layout}
            selected={activeId}
            zoom={zoom}
            fullscreen={isFullscreen}
            theme={theme}
            onSelect={setSelected}
          />
          <div className="pointer-events-none absolute top-3 left-3 flex flex-wrap items-center gap-3 rounded-lg border border-border bg-surface/90 px-2.5 py-1 text-xs text-muted backdrop-blur-xs">
            <span className="inline-flex items-center gap-1.5">
              <span
                className="inline-block h-2.5 w-2.5 rounded-full"
                style={{ backgroundColor: tokens.palette[1] }}
              />
              指标
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span
                className="inline-block h-2.5 w-2.5 rounded-xs"
                style={{ backgroundColor: tokens.palette[0] }}
              />
              数据集
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span
                className="inline-block h-2.5 w-2.5 rotate-45"
                style={{ backgroundColor: tokens.palette[2] }}
              />
              维度
            </span>
          </div>
          <div className="absolute right-3 bottom-3 flex items-center gap-1 rounded-lg border border-border bg-surface p-1 text-xs">
            <button
              type="button"
              aria-label="缩小图谱"
              className="bi-num cursor-pointer rounded px-2 py-0.5 text-foreground hover:bg-surface-secondary"
              onClick={() => adjustZoom(-0.15)}
            >
              −
            </button>
            <span className="bi-num px-1 text-muted">{Math.round(zoom * 100)}%</span>
            <button
              type="button"
              aria-label="放大图谱"
              className="bi-num cursor-pointer rounded px-2 py-0.5 text-foreground hover:bg-surface-secondary"
              onClick={() => adjustZoom(0.15)}
            >
              +
            </button>
            <button
              type="button"
              aria-label="重置视图"
              title="重置视图"
              className="ml-0.5 inline-flex cursor-pointer items-center gap-1 border-l border-separator px-2 py-0.5 text-muted hover:text-foreground"
              onClick={() => {
                setZoom(1)
                setSelected(currentGraph.root)
              }}
            >
              <RotateCcw size={12} aria-hidden="true" />
              重置
            </button>
          </div>
          <div className="pointer-events-none absolute bottom-3 left-3 hidden text-xs text-muted sm:block">
            悬停高亮邻接 · 拖拽节点调整 · 滚轮缩放
          </div>
        </div>
        {renderInspector()}
      </div>
    )
  }

  function renderListWorkspace() {
    const listRelated = neighbors(currentFiltered, activeId).filter(
      (n) => n.node.id !== currentGraph.root,
    )
    return (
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
              aria-pressed={activeId === node.id}
              className={
                'flex min-w-0 cursor-pointer items-center gap-2 rounded-lg border px-3 py-2.5 text-left ' +
                (activeId === node.id
                  ? 'border-foreground bg-surface-secondary'
                  : 'border-border hover:bg-surface-secondary')
              }
              onClick={() => setSelected(node.id)}
            >
              <span className="shrink-0 text-xs text-muted">{label}</span>
              <NodeIcon type={node.type} />
              <span className="break-all">{node.name}</span>
              <ArrowRight className="ml-auto shrink-0" size={14} />
            </button>
          ))}
          {!direct.length && <p>暂无可见关系</p>}
        </div>
        <div className="rounded-xl bg-surface-secondary p-4">
          {activeId === currentGraph.root ? (
            <p className="text-muted">选择一项关系，查看关联指标或上下级维度。</p>
          ) : (
            <>
              <h4 className="mb-2 font-medium">{activeNode?.name}</h4>
              {activeId.startsWith('metric:') && (
                <Button size="sm" onPress={() => open(activeId.slice(7))}>
                  查看指标
                </Button>
              )}
              {listRelated.map(({ node, label }) => (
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
              {!listRelated.length && <p className="text-xs text-muted">暂无其他可见关联</p>}
            </>
          )}
        </div>
      </div>
    )
  }

  return (
    <section
      aria-label="指标关系图谱"
      className="mt-4 space-y-4 rounded-xl border border-border bg-surface p-5 text-sm"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="font-semibold">两层关系 · {root?.name}</h3>
          <span className="bi-num text-xs text-muted">
            {graph.nodes.length} 个节点 · {graph.edges.length} 条关系 ·{' '}
            {graph.engine === 'neo4j' ? 'Neo4j' : '本地语义模型'}
            {graph.degraded ? '（已降级）' : ''}
          </span>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {view === 'graph' && (
            <div
              className="inline-flex rounded-lg border border-border bg-surface-secondary/60 p-0.5"
              role="group"
              aria-label="拓扑布局"
            >
              {LAYOUT_OPTIONS.map((opt) => (
                <button
                  key={opt.value}
                  type="button"
                  aria-pressed={layout === opt.value}
                  className={segmentButtonClass(layout === opt.value)}
                  onClick={() => setLayout(opt.value)}
                >
                  {opt.label}
                </button>
              ))}
            </div>
          )}
          <div
            className="inline-flex rounded-lg border border-border bg-surface-secondary/60 p-0.5"
            role="group"
            aria-label="按节点类型筛选"
          >
            {FILTER_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                aria-pressed={filter === opt.value}
                className={segmentButtonClass(filter === opt.value)}
                onClick={() => setFilter(opt.value)}
              >
                {opt.label}
              </button>
            ))}
          </div>
          <div
            className="inline-flex rounded-lg border border-border bg-surface-secondary/60 p-0.5"
            role="group"
            aria-label="视图切换"
          >
            <button
              type="button"
              aria-pressed={view === 'graph'}
              className={segmentButtonClass(view === 'graph')}
              onClick={() => setView('graph')}
            >
              图形视图
            </button>
            <button
              type="button"
              aria-pressed={view === 'list'}
              className={segmentButtonClass(view === 'list')}
              onClick={() => setView('list')}
            >
              列表视图
            </button>
          </div>
          {view === 'graph' && (
            <button
              type="button"
              className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-foreground hover:bg-surface-secondary"
              onClick={() => setFullscreen(true)}
            >
              <Maximize2 size={12} aria-hidden="true" />
              全屏查看
            </button>
          )}
        </div>
      </div>

      {view === 'graph' ? renderGraphWorkspace(false) : renderListWorkspace()}

      {fullscreen && (
        <BiDialog
          fullscreen
          title={`两层关系 · ${root?.name ?? metric}`}
          onClose={() => setFullscreen(false)}
        >
          <div className="p-2">{renderGraphWorkspace(true)}</div>
        </BiDialog>
      )}
    </section>
  )
}
