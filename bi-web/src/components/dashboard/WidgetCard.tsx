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
  type FilterState,
  type Widget,
} from '../../lib/dashboard'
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
  draft,
  unsaved = false,
  catalog,
  onPick,
  onAsk,
  onAlert,
  toolbar,
}: {
  dashboardId: string
  widget: Widget
  state: FilterState
  /** Bumped by the page's 刷新 button: reload, skipping the cache. */
  refresh: number
  /** Read the draft version (editors in edit mode). */
  draft: boolean
  /** Edited but not saved yet: shown through the preview, without dashboard filters. */
  unsaved?: boolean
  catalog: Catalog | null
  onPick: (dimension: string, value: string) => void
  onAsk: (question: string) => void
  /** Opens the alert dialog for this widget's metric; absent when alerts are not offered. */
  onAlert?: () => void
  toolbar?: React.ReactNode
}) {
  const [loaded, setLoaded] = useState<Loaded>(NOTHING)
  const [csvError, setCsvError] = useState<string | null>(null)
  const [own, setOwn] = useState(0)
  const [menu, setMenu] = useState(false)
  const [showQuery, setShowQuery] = useState(false)
  // Only a click on 刷新 skips the cache, not every later filter change.
  const tokens = useRef({ refresh, own })

  // Everything the data depends on; a new key means a new request.
  const request = JSON.stringify(dataRequest(state, { draft }))
  const widgetJson = JSON.stringify(widget)
  const key = `${request}|${widgetJson}|${refresh}|${own}|${unsaved}`

  useEffect(() => {
    if (widget.kind === 'text') return
    let live = true
    const body = JSON.parse(request) as Record<string, unknown>
    if (tokens.current.refresh !== refresh || tokens.current.own !== own) body.refresh = true
    tokens.current = { refresh, own }
    const w = JSON.parse(widgetJson) as Widget
    const load = unsaved ? api.dashboards.preview(w) : api.dashboards.data(dashboardId, w.id, body)
    load.then(
      (d) => {
        if (live) setLoaded({ key, data: d, error: null, at: new Date() })
      },
      (e: Error) => {
        if (live) setLoaded({ key, data: null, error: e.message, at: null })
      },
    )
    return () => {
      live = false
    }
  }, [dashboardId, widget.kind, key, request, widgetJson, refresh, own, unsaved])

  const loading = widget.kind !== 'text' && loaded.key !== key
  const data = loading ? null : loaded.data
  const error = loading ? null : (loaded.error ?? csvError)
  const loadedAt = loaded.at

  const dimName = (key: string) => catalog?.dimensions.find((d) => d.key === key)?.name ?? key
  const linked = Object.values(state.linkage).flat()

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
            onPick={(column, value) => {
              const dim = dimensionOf(data.result.columns.find((c) => c.name === column))
              if (dim && widget.linkage) onPick(dim, value)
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

function WidgetContent({
  widget,
  data,
  picked,
  onPick,
}: {
  widget: Widget
  data: DataView
  picked: string[]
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
      <Chart
        spec={spec}
        result={result}
        picked={picked}
        onPick={widget.linkage ? onPick : undefined}
      />
    )
  }
  return (
    <>
      <ResultTable result={result} />
      {widget.linkage && <TableLinks result={result} picked={picked} onPick={onPick} />}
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
    <div className="pick-list" role="group" aria-label={`按${column.label}联动其他组件`}>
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
