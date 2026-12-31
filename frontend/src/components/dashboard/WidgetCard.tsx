import { GoalReferenceCard } from '../goals/GoalProgressPanel'
import { needsAttention } from '../../lib/quality'
import { QualityNote } from '../QualityNote'
import { Skeleton } from '@heroui/react'
import {
  BellPlus,
  ChevronRight,
  Code2,
  ExternalLink,
  Download,
  MessageSquarePlus,
  MoreHorizontal,
  RefreshCw,
  TrendingDown,
  TrendingUp,
} from 'lucide-react'
import { useEffect, useEffectEvent, useMemo, useRef, useState } from 'react'
import { describeCalculation, PERIOD } from '../../lib/analysis'
import { api } from '../../lib/api'
import {
  chartView,
  clock,
  dataRequest,
  dimensionOf,
  followUpQuestion,
  kpiFigures,
  rowLimitNote,
  type DataView,
  type DrillStep,
  type FilterState,
  type Widget,
} from '../../lib/dashboard'
import { breadcrumb, drillDown, drillTargets, type DrillTargets } from '../../lib/dashboardView'
import type { DataFreshness } from '../../lib/freshness'
import { formatCell } from '../../lib/format'
import { remainingWarnings, resultTime } from '../../lib/queryTime'
import type { Catalog } from '../../lib/types'
import { Chart } from '../Chart'
import { FreshnessNote } from '../FreshnessNote'
import { PivotTable } from '../PivotTable'
import { ResultTable } from '../ResultTable'
import { BiSelect } from '../ui'

interface Loaded {
  key: string
  data: DataView | null
  error: string | null
  at: Date | null
}

/** Buttons offered under a table for linkage and drill-down. */
const MAX_LINKS = 30

const NOTHING: Loaded = { key: '', data: null, error: null, at: null }

/** Loads one widget's data with the current filters and draws it. Errors stay in the card. */
export function WidgetCard({
  dashboardId,
  batch,
  widget,
  state,
  refresh,
  reload = 0,
  stagger = 0,
  draft,
  version,
  unsaved = false,
  catalog,
  onPick,
  onAsk,
  onAlert,
  onDrill,
  jump,
  onFreshness,
  toolbar,
}: {
  dashboardId: string
  batch?: () => string | undefined
  widget: Widget
  state: FilterState
  /** Bumped by the page's 刷新 button: reload, skipping the cache. */
  refresh: number
  /** Bumped by automatic reload: reload through the cache (it tracks data versions). */
  reload?: number
  /** Milliseconds to wait before an automatic reload, so widgets do not all ask at once. */
  stagger?: number
  /** Read the draft version (editors in edit mode). */
  draft: boolean
  /** Read this published version from the history instead of the current one. */
  version?: number
  /** Edited but not saved yet: shown through the preview, without dashboard filters. */
  unsaved?: boolean
  catalog: Catalog | null
  onPick: (dimension: string, value: string) => void
  onAsk: (question: string) => void
  /** Opens the alert dialog for this widget's metric; absent when alerts are not offered. */
  onAlert?: () => void
  /** Sets this widget's drill-down path; absent where drilling is not offered (editing). */
  onDrill?: (path: DrillStep[]) => void
  /** The dashboard this widget leads to; absent when there is none the viewer can open. */
  jump?: {
    title: string
    open: (data: DataView, picked: { dimension: string; value: string } | null) => void
  }
  /** Reports the datasets' freshness of the loaded data (empty on error). */
  onFreshness?: (widget: string, list: DataFreshness[], risk: boolean) => void
  toolbar?: React.ReactNode
}) {
  // 在真实取数时读取批次，重新渲染或埋点变化不会额外派发。
  const loadBatch = useEffectEvent(() => batch?.())
  const [loaded, setLoaded] = useState<Loaded>(NOTHING)
  const [csvError, setCsvError] = useState<string | null>(null)
  const [own, setOwn] = useState(0)
  const [menu, setMenu] = useState(false)
  const [showQuery, setShowQuery] = useState(false)
  const [pick, setPick] = useState<{
    dimension: string
    value: string
    /** The click already filtered the dashboard; the menu only adds what else it can do. */
    linked: boolean
  } | null>(null)
  const menuRef = useRef<HTMLDivElement>(null)
  // Only a click on 刷新 skips the cache, not every later filter change.
  const tokens = useRef({ refresh, own, reload })
  const path = state.drill?.[widget.id] ?? []

  // Everything the data depends on; a new key means a new request.
  const request = JSON.stringify(dataRequest(state, { draft, widget: widget.id }))
  const widgetJson = JSON.stringify(widget)
  const key = `${request}|${widgetJson}|${refresh}|${own}|${unsaved}|${reload}`

  useEffect(() => {
    if (!menu) return
    const onDown = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) setMenu(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMenu(false)
    }
    document.addEventListener('mousedown', onDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mousedown', onDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [menu])

  useEffect(() => {
    if (widget.kind === 'text' || widget.kind === 'goalProgress') return
    let live = true
    const body = JSON.parse(request) as Record<string, unknown>
    const retry = tokens.current.own !== own
    if (tokens.current.refresh !== refresh || tokens.current.own !== own) body.refresh = true
    const automatic =
      tokens.current.reload !== reload &&
      tokens.current.refresh === refresh &&
      tokens.current.own === own
    tokens.current = { refresh, own, reload }
    const w = JSON.parse(widgetJson) as Widget
    const group = retry ? undefined : loadBatch()
    const fetchData = () => {
      const load = unsaved
        ? api.dashboards.preview(w)
        : version === undefined
          ? api.dashboards.data(dashboardId, w.id, body, group)
          : api.dashboards.versionData(dashboardId, version, w.id, body)
      load.then(
        (d) => {
          if (live) setLoaded({ key, data: d, error: null, at: new Date() })
        },
        (e: Error) => {
          if (live) setLoaded({ key, data: null, error: e.message, at: null })
        },
      )
    }
    const timer = automatic && stagger > 0 ? window.setTimeout(fetchData, stagger) : null
    if (timer === null) fetchData()
    return () => {
      live = false
      if (timer !== null) window.clearTimeout(timer)
    }
  }, [
    dashboardId,
    widget.kind,
    key,
    request,
    widgetJson,
    refresh,
    own,
    unsaved,
    reload,
    stagger,
    version,
  ])

  // Tell the page how current this widget's data is, for the dashboard's 数据截至 line.
  useEffect(() => {
    if (
      !onFreshness ||
      widget.kind === 'text' ||
      widget.kind === 'goalProgress' ||
      loaded.key !== key
    )
      return
    onFreshness(
      widget.id,
      loaded.data?.result.freshness ?? [],
      needsAttention(loaded.data?.result.quality),
    )
  }, [onFreshness, widget.id, widget.kind, loaded, key])

  const loading = widget.kind !== 'text' && widget.kind !== 'goalProgress' && loaded.key !== key
  const data = loading ? null : loaded.data
  const error = loading ? null : (loaded.error ?? csvError)
  const loadedAt = loaded.at

  const dimName = (k: string) => catalog?.dimensions.find((d) => d.key === k)?.name ?? k
  const fieldName = (k: string) => catalog?.metrics.find((m) => m.key === k)?.name ?? dimName(k)
  const linked = Object.values(state.linkage).flat()
  // A drilled widget shows a finer dimension than the dashboard links on: it only drills further.
  const canLink = widget.linkage && path.length === 0

  /**
   * A click on a value: link at once, unless a finer level or another dashboard is at hand, which
   * the viewer chooses between. Other dimensions to drill to are offered either way.
   */
  const choose = (dimension: string, value: string) => {
    const options = onDrill ? data?.options : null
    const targets = drillTargets(catalog, options, dimension)
    // 目录可能晚于数据到达，是否可展开以服务端给出的维度为准，名称在渲染时补上。
    const drillable = !!options?.from.includes(dimension) && options.to.length > 0
    const ask = targets.finer.length > 0 || jump !== undefined
    if (canLink && !ask) {
      onPick(dimension, value)
      // 再次点击已选的值是取消筛选。
      if (!drillable || state.linkage[dimension]?.includes(value)) {
        setPick(null)
        return
      }
    }
    if (ask || drillable) setPick({ dimension, value, linked: canLink && !ask })
  }

  // 菜单按最新的目录和数据计算可展开项，不沿用点击那一刻的结果。重新取数时用最近一次的响应。
  const targets =
    pick && drillTargets(catalog, onDrill ? loaded.data?.options : null, pick.dimension)
  const offers =
    !!targets && (targets.finer.length > 0 || targets.other.length > 0 || jump !== undefined)

  const exportCsv = async () => {
    if (!data) return
    try {
      const blob = await api.resultCsv(data.result.resultId)
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = `${widget.title || widget.id}.csv`
      a.click()
      URL.revokeObjectURL(url)
    } catch (e) {
      setCsvError((e as Error).message)
    }
    setMenu(false)
  }

  return (
    <section
      className={`widget kind-${widget.kind} h-${widget.layout.h} flex flex-col rounded-2xl border border-border bg-surface p-4 shadow-xs transition-shadow duration-150 hover:shadow-md`}
      style={
        widget.layout.box
          ? {
              gridColumn: `${widget.layout.box.x + 1} / span ${widget.layout.w}`,
              gridRow: `${widget.layout.box.y + 1} / span ${widget.layout.box.rows}`,
            }
          : { gridColumn: `span ${widget.layout.w}` }
      }
      aria-label={widget.title || '组件'}
    >
      <div className="widget-head mb-2 flex items-center justify-between gap-2">
        <h3 className="m-0 truncate text-sm font-semibold tracking-tight text-foreground">
          {widget.title || '未命名组件'}
        </h3>
        {widget.kind !== 'text' && widget.kind !== 'goalProgress' && (
          <div ref={menuRef} className="widget-menu relative shrink-0">
            <button
              type="button"
              className="link inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-muted transition-colors hover:bg-surface-secondary hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-accent"
              aria-expanded={menu}
              aria-label={`${widget.title || '组件'}的更多操作`}
              onClick={() => setMenu((m) => !m)}
            >
              <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
            </button>
            {menu && (
              <ul
                className="menu absolute top-full right-0 z-30 m-0 mt-1 flex min-w-[164px] list-none flex-col gap-0.5 rounded-xl border border-border bg-overlay p-1.5 shadow-lg"
                role="menu"
              >
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                    onClick={() => {
                      setOwn((n) => n + 1)
                      setMenu(false)
                    }}
                  >
                    <RefreshCw className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                    <span>刷新</span>
                  </button>
                </li>
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    disabled={!data}
                    className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary disabled:cursor-not-allowed disabled:opacity-45"
                    onClick={() => void exportCsv()}
                  >
                    <Download className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                    <span>导出 CSV</span>
                  </button>
                </li>
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                    onClick={() => {
                      setMenu(false)
                      onAsk(followUpQuestion(widget, state, data?.result.lineage.resolvedTime))
                    }}
                  >
                    <MessageSquarePlus className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                    <span>在问数中追问</span>
                  </button>
                </li>
                {jump && (
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      disabled={!data}
                      className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary disabled:cursor-not-allowed disabled:opacity-45"
                      onClick={() => {
                        setMenu(false)
                        if (data) jump.open(data, null)
                      }}
                    >
                      <ExternalLink className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                      <span>打开「{jump.title}」</span>
                    </button>
                  </li>
                )}
                {onAlert && (
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                      onClick={() => {
                        setMenu(false)
                        onAlert()
                      }}
                    >
                      <BellPlus className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                      <span>设置告警</span>
                    </button>
                  </li>
                )}
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                    onClick={() => {
                      setShowQuery((v) => !v)
                      setMenu(false)
                    }}
                  >
                    <Code2 className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                    <span>{showQuery ? '隐藏查询' : '查看查询'}</span>
                  </button>
                </li>
              </ul>
            )}
          </div>
        )}
      </div>

      {toolbar}

      {path.length > 0 && onDrill && (
        <nav
          className="drill-path mb-2 flex flex-wrap items-center gap-1 rounded-lg bg-surface-secondary/70 px-2.5 py-1 text-xs"
          aria-label="下钻路径"
        >
          {breadcrumb(catalog, path).map((part, i, all) =>
            i === all.length - 1 ? (
              <span
                key={part.depth}
                aria-current="location"
                className="font-semibold text-foreground"
              >
                {part.label}
              </span>
            ) : (
              <span key={part.depth} className="inline-flex items-center gap-1">
                <button
                  type="button"
                  className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
                  onClick={() => onDrill(path.slice(0, part.depth))}
                >
                  {part.label}
                </button>
                <ChevronRight className="h-3 w-3 text-muted" aria-hidden="true" />
              </span>
            ),
          )}
          {data?.drill && (
            <span className="muted small text-[11px] text-muted">· 按{dimName(data.drill.at)}</span>
          )}
        </nav>
      )}

      {pick && targets && offers && (
        <DrillMenu
          value={pick.value}
          targets={targets}
          canLink={canLink && !pick.linked}
          passive={pick.linked}
          jump={jump?.title}
          onJump={() => {
            const { dimension, value } = pick
            setPick(null)
            if (data) jump?.open(data, { dimension, value })
          }}
          onDrill={(to) => {
            setPick(null)
            onDrill?.(drillDown(path, pick.dimension, pick.value, to))
          }}
          onLink={() => {
            setPick(null)
            onPick(pick.dimension, pick.value)
          }}
          onClose={() => setPick(null)}
        />
      )}

      {data?.notices?.map((n) => (
        <p key={n} className="warning m-0 mb-2" role="note">
          {n}
        </p>
      ))}

      <div className="widget-body flex flex-1 flex-col justify-center">
        {widget.kind === 'goalProgress' && widget.goalRef && (
          <GoalReferenceCard
            key={JSON.stringify([widget.goalRef, refresh, reload])}
            reference={widget.goalRef}
            board
          />
        )}
        {widget.kind === 'text' && (
          <p className="widget-text m-0 text-sm leading-relaxed whitespace-pre-wrap text-foreground">
            {widget.text}
          </p>
        )}
        {loading && (
          <div className="flex flex-col gap-2.5 py-4" role="status">
            <span className="visually-hidden">加载中…</span>
            <Skeleton className="h-5 w-1/3 rounded-lg" />
            <Skeleton className="h-28 w-full rounded-xl" />
          </div>
        )}
        {error && (
          <p
            className="widget-error m-0 rounded-xl bg-danger-soft px-3.5 py-2.5 text-xs text-danger-soft-foreground"
            role="alert"
          >
            {error}
          </p>
        )}
        {data && !loading && !error && (
          <WidgetContent
            widget={widget}
            data={data}
            picked={linked}
            compact={version !== undefined}
            clickable={canLink || (!!onDrill && !!data.options) || !!jump}
            onPick={(column, value) => {
              const dim = dimensionOf(data.result.columns.find((c) => c.name === column))
              if (dim) choose(dim, value)
            }}
          />
        )}
        {data && !loading && !error && <Warnings widget={widget} data={data} />}
        {data && !error && <RowLimit widget={widget} data={data} />}
        {showQuery && widget.query && (
          <div className="widget-query mt-3 flex flex-col gap-2">
            <pre
              aria-label="语义查询"
              className="m-0 max-h-48 overflow-auto rounded-xl border border-separator bg-surface-secondary p-3 font-mono text-[11px] text-foreground"
            >
              {JSON.stringify(widget.query, null, 2)}
            </pre>
            {widget.calculations && (
              <ul
                aria-label="计算字段"
                className="m-0 flex list-none flex-col gap-1 p-0 text-xs text-muted"
              >
                {widget.calculations.map((c) => (
                  <li key={c.label}>
                    <strong className="text-foreground">{c.label}</strong>{' '}
                    {describeCalculation(c, fieldName)}
                  </li>
                ))}
              </ul>
            )}
            {data?.result.sql && (
              <pre
                aria-label="SQL"
                className="m-0 max-h-48 overflow-auto rounded-xl border border-separator bg-surface-secondary p-3 font-mono text-[11px] text-foreground"
              >
                {data.result.sql}
              </pre>
            )}
          </div>
        )}
      </div>

      {unsaved && widget.kind !== 'text' && widget.kind !== 'goalProgress' && (
        <p className="widget-foot m-0 mt-2 border-t border-separator/60 pt-2 text-[11px] text-warning-soft-foreground">
          未保存的组件：保存草稿后才会应用看板筛选。
        </p>
      )}
      {data && !error && <QualityNote value={data.result.quality} compact />}
      {data && !error && (
        <p className="widget-foot bi-num m-0 mt-2 border-t border-separator/60 pt-2 text-[11px] text-muted">
          {resultTime(data.result) && <span>{resultTime(data.result)} · </span>}
          口径：{data.result.lineage.calibers.join('、') || '—'}
          <FreshnessNote list={data.result.freshness} />
          {loadedAt && ` · ${clock(loadedAt)} 数据`}
          {data.result.cached && ' · 缓存'}
          {data.ignored.length > 0 &&
            ` · 不受「${data.ignored.map(dimName).join('」「')}」筛选影响`}
        </p>
      )}
    </section>
  )
}

/** Other dimensions offered as buttons; more than that go into a list. */
const MAX_BUTTONS = 4

const MENU_BUTTON =
  'cursor-pointer rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-foreground transition-colors hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground'

/** What a clicked value can do: drill, open another dashboard, or filter this one. */
function DrillMenu({
  value,
  targets,
  canLink,
  passive,
  jump,
  onDrill,
  onLink,
  onJump,
  onClose,
}: {
  value: string
  targets: DrillTargets
  canLink: boolean
  /** Shown beside a click that already did its work: leave the focus where it is. */
  passive: boolean
  /** Title of the dashboard to jump to. */
  jump?: string
  onJump: () => void
  onDrill: (to: string) => void
  onLink: () => void
  onClose: () => void
}) {
  const group = useRef<HTMLDivElement>(null)
  const [chosen, setTo] = useState('')
  const to = targets.other.some((t) => t.key === chosen) ? chosen : (targets.other[0]?.key ?? '')
  useEffect(() => {
    if (!passive) group.current?.querySelector('button')?.focus()
  }, [passive])
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])
  return (
    <div
      ref={group}
      className="drill-menu mb-2.5 flex flex-wrap items-center gap-1.5 rounded-xl border border-accent/25 bg-accent-soft/50 px-3 py-2 text-xs"
      role="group"
      aria-label={`对「${value}」的操作`}
    >
      <strong className="mr-1 text-foreground">{value}</strong>
      {targets.finer.map((t) => (
        <button type="button" key={t.key} onClick={() => onDrill(t.key)} className={MENU_BUTTON}>
          下钻到 {t.name}
        </button>
      ))}
      {targets.other.length <= MAX_BUTTONS ? (
        targets.other.map((t) => (
          <button type="button" key={t.key} onClick={() => onDrill(t.key)} className={MENU_BUTTON}>
            按 {t.name} 展开
          </button>
        ))
      ) : (
        <>
          <BiSelect
            size="sm"
            aria-label="其他维度"
            value={to}
            onChange={(e) => setTo(e.target.value)}
          >
            {targets.other.map((t) => (
              <option key={t.key} value={t.key}>
                {t.name}
              </option>
            ))}
          </BiSelect>
          <button type="button" onClick={() => onDrill(to)} className={MENU_BUTTON}>
            按此维度展开
          </button>
        </>
      )}
      {jump && (
        <button type="button" onClick={onJump} className={MENU_BUTTON}>
          打开「{jump}」
        </button>
      )}
      {canLink && (
        <button type="button" onClick={onLink} className={MENU_BUTTON}>
          按「{value}」筛选看板
        </button>
      )}
      <button
        type="button"
        className="link ml-auto cursor-pointer border-0 bg-transparent px-1.5 py-0.5 text-xs text-muted hover:text-foreground"
        onClick={onClose}
      >
        {passive ? '关闭' : '取消'}
      </button>
    </div>
  )
}

function WidgetContent({
  widget,
  data,
  picked,
  clickable,
  compact,
  onPick,
}: {
  widget: Widget
  data: DataView
  picked: string[]
  /** Values can be clicked (to link or drill). */
  clickable: boolean
  /** Shown in the narrower history preview: smaller figures, so they stay inside the card. */
  compact: boolean
  onPick: (column: string, value: string) => void
}) {
  const result = data.result
  // 图表随配置对象重绘，结果不变时保持同一个对象。
  const chart = useMemo(() => chartView(widget, result), [widget, result])
  if (result.rows.length === 0) {
    return <p className="empty m-0 py-8 text-center text-xs text-muted">所选范围内没有数据</p>
  }
  if (widget.kind === 'kpi') {
    const k = kpiFigures(result)
    const change = typeof k.change === 'number' ? k.change : null
    return (
      <div className="kpi flex flex-col justify-center gap-2 py-3">
        <p
          className={`kpi-value bi-num m-0 font-bold tracking-tight text-foreground ${
            compact ? 'text-2xl' : 'text-3xl sm:text-4xl'
          }`}
        >
          {k.metric ? formatCell(k.value, k.metric) : '—'}
        </p>
        {k.changeColumn && (
          <p
            className={`kpi-change bi-num m-0 inline-flex w-fit items-center gap-1 rounded-full px-2.5 py-0.5 text-xs font-semibold ${
              change === null
                ? 'bg-default-soft text-default-soft-foreground'
                : change >= 0
                  ? 'up bg-success-soft text-success-soft-foreground'
                  : 'down bg-danger-soft text-danger-soft-foreground'
            }`}
          >
            {change !== null &&
              (change >= 0 ? (
                <TrendingUp className="h-3.5 w-3.5" aria-hidden="true" />
              ) : (
                <TrendingDown className="h-3.5 w-3.5" aria-hidden="true" />
              ))}
            <span>
              {k.changeColumn.label.replace(/^.*\s/, '')} {formatCell(k.change, k.changeColumn)}
            </span>
          </p>
        )}
      </div>
    )
  }
  if (data.pivot) {
    const { rows, column } = data.pivot
    return (
      <>
        <PivotTable key={JSON.stringify(widget.pivot)} result={result} {...data.pivot} />
        {clickable &&
          [rows.find((r) => r !== PERIOD), column].map(
            (axis) =>
              axis && (
                <TableLinks
                  key={axis}
                  axis={axis}
                  result={result}
                  picked={picked}
                  onPick={onPick}
                />
              ),
          )}
      </>
    )
  }
  if (chart) {
    return (
      <>
        <Chart
          spec={chart.spec}
          result={result}
          picked={picked}
          onPick={clickable ? onPick : undefined}
        />
        {chart.note && (
          <p className="m-0 mt-2 text-xs text-muted" role="note">
            {chart.note}
          </p>
        )}
      </>
    )
  }
  return (
    <>
      <ResultTable result={result} scroll={result.rows.length > 20} limitNote={false} timeShown />
      {clickable && <TableLinks result={result} picked={picked} onPick={onPick} />}
    </>
  )
}

/** 口径切换、底表分段等取数提示。明细表自带这些提示，其余图形在这里显示。 */
function Warnings({ widget, data }: { widget: Widget; data: DataView }) {
  const { result } = data
  const shownByTable =
    widget.kind !== 'kpi' && !data.pivot && result.rows.length > 0 && !chartView(widget, result)
  if (shownByTable) return null
  return remainingWarnings(result).map((w) => (
    <p key={w} className="warning m-0 mt-2" role="note">
      {w}
    </p>
  ))
}

/** Says that a widget stops at its row limit. Nothing when every row is shown. */
export function RowLimit({ widget, data }: { widget: Widget; data: DataView }) {
  const note = rowLimitNote(widget, data.result, !!data.pivot?.summaries.length)
  if (!note) return null
  return (
    <p className="widget-limit bi-num m-0 mt-2 text-xs text-muted" role="note">
      {note}
    </p>
  )
}

/** Table widgets: the values of one dimension (the first by default) as buttons, for linkage. */
function TableLinks({
  axis,
  result,
  picked,
  onPick,
}: {
  /** Name of the result column to list. */
  axis?: string
  result: DataView['result']
  picked: string[]
  onPick: (column: string, value: string) => void
}) {
  const column = result.columns.find((c) => (axis ? c.name === axis : c.role === 'dimension'))
  if (!column) return null
  const all = [...new Set(result.rows.map((r) => String(r[column.name])))]
  const values = all.slice(0, MAX_LINKS)
  return (
    <div
      className="pick-list mt-2.5 flex flex-wrap gap-1.5"
      role="group"
      aria-label={`点击${column.label}的取值`}
    >
      {values.map((v) => {
        const active = picked.includes(v)
        return (
          <button
            type="button"
            key={v}
            aria-pressed={active}
            onClick={() => onPick(column.name, v)}
            className={`cursor-pointer rounded-full border px-2.5 py-0.5 text-xs font-medium transition-colors ${
              active
                ? 'border-accent bg-accent text-accent-foreground'
                : 'border-border bg-surface-secondary/70 text-foreground hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground'
            }`}
          >
            {v}
          </button>
        )
      })}
      {all.length > MAX_LINKS && (
        <span className="bi-num self-center text-xs text-muted">
          只列出前 {MAX_LINKS} 个取值，共 {all.length} 个
        </span>
      )}
    </div>
  )
}
