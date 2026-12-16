import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  TIME_OPTIONS,
  timeKey,
  withoutKey,
  type DashboardSpec,
  type FilterState,
} from '../../lib/dashboard'
import type { Catalog } from '../../lib/types'

/** Time and dimension filters, and the values clicked on charts (linkage). */
export function FilterBar({
  dashboardId,
  spec,
  state,
  catalog,
  rowFiltered,
  onChange,
  onReset,
  configure,
}: {
  dashboardId: string
  spec: DashboardSpec
  state: FilterState
  catalog: Catalog | null
  rowFiltered: Record<string, string[]>
  onChange: (next: FilterState) => void
  onReset: () => void
  /** Edit mode: a button that opens the filter settings. */
  configure?: React.ReactNode
}) {
  const dimName = (key: string) => catalog?.dimensions.find((d) => d.key === key)?.name ?? key
  const linkage = Object.entries(state.linkage).filter(([, v]) => v.length > 0)
  const time = spec.filters.time
  const restricted = Object.entries(rowFiltered)
  if (!time && spec.filters.dimensions.length === 0 && linkage.length === 0 && !configure) {
    return null
  }
  return (
    <div className="filter-bar" role="group" aria-label="看板筛选">
      {time && (
        <label className="filter">
          <span>时间</span>
          <select
            value={timeKey(state.time) || timeKey(time.default)}
            onChange={(e) => {
              const o = TIME_OPTIONS.find((x) => x.key === e.target.value)
              if (o) onChange({ ...state, time: o.range })
            }}
          >
            {timeKey(state.time) === 'custom' && <option value="custom">自定义</option>}
            {TIME_OPTIONS.map((o) => (
              <option key={o.key} value={o.key}>
                {o.label}
              </option>
            ))}
          </select>
        </label>
      )}
      {spec.filters.dimensions.map((f) => (
        <DimensionFilter
          key={f.dimension}
          dashboardId={dashboardId}
          name={dimName(f.dimension)}
          dimension={f.dimension}
          selected={state.dimensions[f.dimension] ?? []}
          onChange={(values) =>
            onChange({ ...state, dimensions: { ...state.dimensions, [f.dimension]: values } })
          }
        />
      ))}
      {linkage.map(([dim, values]) => (
        <span className="chip linkage" key={dim}>
          联动：{dimName(dim)} = {values.join('、')}
          <button
            type="button"
            aria-label={`取消联动${dimName(dim)}`}
            onClick={() => {
              onChange({ ...state, linkage: withoutKey(state.linkage, dim) })
            }}
          >
            ×
          </button>
        </span>
      ))}
      <button type="button" className="link" onClick={onReset}>
        恢复默认
      </button>
      {configure}
      {restricted.length > 0 && (
        <p className="muted row-filtered">
          你看到的数据已按你的数据权限过滤（
          {restricted.map(([d, v]) => `${dimName(d)}：${v.join('、') || '无'}`).join('；')}）。
        </p>
      )}
    </div>
  )
}

/** A dimension filter: a dropdown of checkboxes; values load when first opened. */
function DimensionFilter({
  dashboardId,
  name,
  dimension,
  selected,
  onChange,
}: {
  dashboardId: string
  name: string
  dimension: string
  selected: string[]
  onChange: (values: string[]) => void
}) {
  const [values, setValues] = useState<string[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState(false)
  const ref = useRef<HTMLDetailsElement>(null)

  useEffect(() => {
    if (!open || values) return
    api.dashboards
      .filterValues(dashboardId, dimension)
      .then(setValues, (e: Error) => setError(e.message))
  }, [open, values, dashboardId, dimension])

  // Close when focus or a click leaves the dropdown.
  useEffect(() => {
    if (!open) return
    const close = (e: Event) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener('mousedown', close)
    document.addEventListener('focusin', close)
    return () => {
      document.removeEventListener('mousedown', close)
      document.removeEventListener('focusin', close)
    }
  }, [open])

  const summary = selected.length === 0 ? '全部' : selected.join('、')
  return (
    <details
      ref={ref}
      className="filter dimension-filter"
      open={open}
      onToggle={(e) => setOpen((e.target as HTMLDetailsElement).open)}
    >
      <summary aria-label={`${name}：${summary}`}>
        <span>{name}</span> <strong>{summary}</strong>
      </summary>
      <div className="dropdown">
        {error && <p role="alert">{error}</p>}
        {!values && !error && <p role="status">加载中…</p>}
        {values && values.length === 0 && <p className="muted">没有可选的值</p>}
        {values?.map((v) => (
          <label key={v} className="check">
            <input
              type="checkbox"
              checked={selected.includes(v)}
              onChange={(e) =>
                onChange(e.target.checked ? [...selected, v] : selected.filter((x) => x !== v))
              }
            />
            {v}
          </label>
        ))}
        {selected.length > 0 && (
          <button type="button" className="link" onClick={() => onChange([])}>
            清除（全部）
          </button>
        )}
      </div>
    </details>
  )
}
