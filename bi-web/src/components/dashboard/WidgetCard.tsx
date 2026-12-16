import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  chartFor,
  clock,
  dataRequest,
  dimensionOf,
  followUpQuestion,
  kpiFigures,
  type DataView,
  type DrillStep,
  type FilterState,
  type Widget,
} from '../../lib/dashboard'
import { breadcrumb, drillDown, drillTargets } from '../../lib/dashboardView'
import type { DataFreshness } from '../../lib/freshness'
import { formatCell } from '../../lib/format'
import type { Catalog } from '../../lib/types'
import { Chart } from '../Chart'
import { FreshnessNote } from '../FreshnessNote'
import { ResultTable } from '../ResultTable'

interface Loaded {
  key: string
  data: DataView | null
  error: string | null
  at: Date | null
}

const NOTHING: Loaded = { key: '', data: null, error: null, at: null }

/** Loads one widget's data with the current filters and draws it. Errors stay in the card. */
export function WidgetCard({
  dashboardId,
  widget,
  state,
  refresh,
  reload = 0,
  stagger = 0,
  draft,
  unsaved = false,
  catalog,
  onPick,
  onAsk,
  onAlert,
  onDrill,
  onFreshness,
  toolbar,
}: {
  dashboardId: string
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
  /** Edited but not saved yet: shown through the preview, without dashboard filters. */
  unsaved?: boolean
  catalog: Catalog | null
  onPick: (dimension: string, value: string) => void
  onAsk: (question: string) => void
  /** Opens the alert dialog for this widget's metric; absent when alerts are not offered. */
  onAlert?: () => void
  /** Sets this widget's drill-down path; absent where drilling is not offered (editing). */
  onDrill?: (path: DrillStep[]) => void
  /** Reports the datasets' freshness of the loaded data (empty on error). */
  onFreshness?: (widget: string, list: DataFreshness[]) => void
  toolbar?: React.ReactNode
}) {
  const [loaded, setLoaded] = useState<Loaded>(NOTHING)
  const [csvError, setCsvError] = useState<string | null>(null)
  const [own, setOwn] = useState(0)
  const [menu, setMenu] = useState(false)
  const [showQuery, setShowQuery] = useState(false)
  const [pick, setPick] = useState<{
    dimension: string
    value: string
    targets: { key: string; name: string }[]
  } | null>(null)
  // Only a click on 刷新 skips the cache, not every later filter change.
  const tokens = useRef({ refresh, own, reload })
  const path = state.drill?.[widget.id] ?? []

  // Everything the data depends on; a new key means a new request.
  const request = JSON.stringify(dataRequest(state, { draft, widget: widget.id }))
  const widgetJson = JSON.stringify(widget)
  const key = `${request}|${widgetJson}|${refresh}|${own}|${unsaved}|${reload}`

  useEffect(() => {
    if (widget.kind === 'text') return
    let live = true
    const body = JSON.parse(request) as Record<string, unknown>
    if (tokens.current.refresh !== refresh || tokens.current.own !== own) body.refresh = true
    const automatic =
      tokens.current.reload !== reload &&
      tokens.current.refresh === refresh &&
      tokens.current.own === own
    tokens.current = { refresh, own, reload }
    const w = JSON.parse(widgetJson) as Widget
    const fetchData = () => {
      const load = unsaved
        ? api.dashboards.preview(w)
        : api.dashboards.data(dashboardId, w.id, body)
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
  }, [dashboardId, widget.kind, key, request, widgetJson, refresh, own, unsaved, reload, stagger])

  // Tell the page how current this widget's data is, for the dashboard's 数据截至 line.
  useEffect(() => {
    if (!onFreshness || widget.kind === 'text' || loaded.key !== key) return
    onFreshness(widget.id, loaded.data?.result.freshness ?? [])
  }, [onFreshness, widget.id, widget.kind, loaded, key])

  const loading = widget.kind !== 'text' && loaded.key !== key
  const data = loading ? null : loaded.data
  const error = loading ? null : (loaded.error ?? csvError)
  const loadedAt = loaded.at

  const dimName = (key: string) => catalog?.dimensions.find((d) => d.key === key)?.name ?? key
  const linked = Object.values(state.linkage).flat()
  // A drilled widget shows a finer dimension than the dashboard links on: it only drills further.
  const canLink = widget.linkage && path.length === 0

  /** A click on a value: offer the drill-down when there is one, otherwise link. */
  const choose = (dimension: string, value: string) => {
    const targets = onDrill ? drillTargets(catalog, widget, path, dimension) : []
    if (targets.length === 0) {
      if (canLink) onPick(dimension, value)
      return
    }
    setPick({ dimension, value, targets })
  }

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
      className={`widget kind-${widget.kind} h-${widget.layout.h}`}
      style={{ gridColumn: `span ${widget.layout.w}` }}
      aria-label={widget.title || '组件'}
    >
      <div className="widget-head">
        <h3>{widget.title || '未命名组件'}</h3>
        {widget.kind !== 'text' && (
          <div className="widget-menu">
            <button
              type="button"
              className="link"
              aria-expanded={menu}
              aria-label={`${widget.title || '组件'}的更多操作`}
              onClick={() => setMenu((m) => !m)}
            >
              ⋯
            </button>
            {menu && (
              <ul className="menu" role="menu">
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    onClick={() => {
                      setOwn((n) => n + 1)
                      setMenu(false)
                    }}
                  >
                    刷新
                  </button>
                </li>
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    disabled={!data}
                    onClick={() => void exportCsv()}
                  >
                    导出 CSV
                  </button>
                </li>
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    onClick={() => {
                      setMenu(false)
                      onAsk(followUpQuestion(widget, state))
                    }}
                  >
                    在问数中追问
                  </button>
                </li>
                {onAlert && (
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      onClick={() => {
                        setMenu(false)
                        onAlert()
                      }}
                    >
                      设置告警
                    </button>
                  </li>
                )}
                <li role="none">
                  <button
                    type="button"
                    role="menuitem"
                    onClick={() => {
                      setShowQuery((v) => !v)
                      setMenu(false)
                    }}
                  >
                    {showQuery ? '隐藏查询' : '查看查询'}
                  </button>
                </li>
              </ul>
            )}
          </div>
        )}
      </div>
      {toolbar}
      {path.length > 0 && onDrill && (
        <nav className="drill-path" aria-label="下钻路径">
          {breadcrumb(catalog, path).map((part, i, all) =>
            i === all.length - 1 ? (
              <span key={part.depth} aria-current="location">
                {part.label}
              </span>
            ) : (
              <span key={part.depth}>
                <button
                  type="button"
                  className="link"
                  onClick={() => onDrill(path.slice(0, part.depth))}
                >
                  {part.label}
                </button>
                <span aria-hidden="true"> › </span>
              </span>
            ),
          )}
          {data?.drill && <span className="muted small"> · 按{dimName(data.drill.at)}</span>}
        </nav>
      )}
      {pick && (
        <DrillMenu
          value={pick.value}
          targets={pick.targets}
          canLink={canLink}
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
      <div className="widget-body">
        {widget.kind === 'text' && <p className="widget-text">{widget.text}</p>}
        {loading && <p role="status">加载中…</p>}
        {error && (
          <p className="widget-error" role="alert">
            {error}
          </p>
        )}
        {data && !loading && !error && (
          <WidgetContent
            widget={widget}
            data={data}
            picked={linked}
            clickable={canLink || (!!onDrill && path.length < 3)}
            onPick={(column, value) => {
              const dim = dimensionOf(data.result.columns.find((c) => c.name === column))
              if (dim) choose(dim, value)
            }}
          />
        )}
        {showQuery && widget.query && (
          <div className="widget-query">
            <pre aria-label="语义查询">{JSON.stringify(widget.query, null, 2)}</pre>
            {data?.result.sql && <pre aria-label="SQL">{data.result.sql}</pre>}
          </div>
        )}
      </div>
      {unsaved && widget.kind !== 'text' && (
        <p className="widget-foot">未保存的组件：保存草稿后才会应用看板筛选。</p>
      )}
      {data && !error && (
        <p className="widget-foot">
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

/** What a clicked value can do: drill into a finer dimension, or filter the dashboard. */
function DrillMenu({
  value,
  targets,
  canLink,
  onDrill,
  onLink,
  onClose,
}: {
  value: string
  targets: { key: string; name: string }[]
  canLink: boolean
  onDrill: (to: string) => void
  onLink: () => void
  onClose: () => void
}) {
  const first = useRef<HTMLButtonElement>(null)
  useEffect(() => first.current?.focus(), [])
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])
  return (
    <div className="drill-menu" role="group" aria-label={`对「${value}」的操作`}>
      <strong>{value}</strong>
      {targets.map((t, i) => (
        <button
          type="button"
          key={t.key}
          ref={i === 0 ? first : undefined}
          onClick={() => onDrill(t.key)}
        >
          下钻到 {t.name}
        </button>
      ))}
      {canLink && (
        <button type="button" onClick={onLink}>
          按「{value}」筛选看板
        </button>
      )}
      <button type="button" className="link" onClick={onClose}>
        取消
      </button>
    </div>
  )
}

function WidgetContent({
  widget,
  data,
  picked,
  clickable,
  onPick,
}: {
  widget: Widget
  data: DataView
  picked: string[]
  /** Values can be clicked (to link or drill). */
  clickable: boolean
  onPick: (column: string, value: string) => void
}) {
  const result = data.result
  if (result.rows.length === 0) return <p className="empty">所选范围内没有数据</p>
  if (widget.kind === 'kpi') {
    const k = kpiFigures(result)
    const change = typeof k.change === 'number' ? k.change : null
    return (
      <div className="kpi">
        <p className="kpi-value">{k.metric ? formatCell(k.value, k.metric) : '—'}</p>
        {k.changeColumn && (
          <p className={`kpi-change ${change === null ? '' : change >= 0 ? 'up' : 'down'}`}>
            {k.changeColumn.label.replace(/^.*\s/, '')} {formatCell(k.change, k.changeColumn)}
            {change !== null && (change >= 0 ? ' ▲' : ' ▼')}
          </p>
        )}
      </div>
    )
  }
  const spec = chartFor(widget, result)
  if (spec) {
    return (
      <Chart spec={spec} result={result} picked={picked} onPick={clickable ? onPick : undefined} />
    )
  }
  return (
    <>
      <ResultTable result={result} />
      {clickable && <TableLinks result={result} picked={picked} onPick={onPick} />}
    </>
  )
}

/** Table widgets: the first dimension's values as buttons, for linkage. */
function TableLinks({
  result,
  picked,
  onPick,
}: {
  result: DataView['result']
  picked: string[]
  onPick: (column: string, value: string) => void
}) {
  const column = result.columns.find((c) => c.role === 'dimension')
  if (!column) return null
  const values = [...new Set(result.rows.map((r) => String(r[column.name])))].slice(0, 30)
  return (
    <div className="pick-list" role="group" aria-label={`点击${column.label}的取值`}>
      {values.map((v) => (
        <button
          type="button"
          key={v}
          aria-pressed={picked.includes(v)}
          onClick={() => onPick(column.name, v)}
        >
          {v}
        </button>
      ))}
    </div>
  )
}
