import { Calendar, ChevronDown, RotateCcw, ShieldAlert, X } from 'lucide-react'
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
import { BiSelect } from '../ui'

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
    <div
      className="filter-bar mb-4 flex flex-wrap items-center gap-2.5 rounded-2xl border border-border bg-surface px-4 py-3 shadow-2xs"
      role="group"
      aria-label="看板筛选"
    >
      {time && (
        <label className="filter inline-flex items-center gap-2 text-xs font-medium text-muted">
          <Calendar className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
          <span>时间</span>
          <BiSelect
            size="sm"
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
          </BiSelect>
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
        <span
          className="chip linkage inline-flex items-center gap-1 rounded-full bg-accent-soft px-2.5 py-1 text-xs font-medium text-accent-soft-foreground"
          key={dim}
        >
          <span>
            联动：{dimName(dim)} = {values.join('、')}
          </span>
          <button
            type="button"
            className="inline-flex h-4 w-4 cursor-pointer items-center justify-center rounded-full border-0 bg-transparent p-0 text-current opacity-75 hover:bg-accent/20 hover:opacity-100"
            aria-label={`取消联动${dimName(dim)}`}
            onClick={() => {
              onChange({ ...state, linkage: withoutKey(state.linkage, dim) })
            }}
          >
            <X className="h-3 w-3" aria-hidden="true" />
          </button>
        </span>
      ))}

      <button
        type="button"
        className="link inline-flex cursor-pointer items-center gap-1 rounded-lg border-0 bg-transparent px-2 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground"
        onClick={onReset}
      >
        <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
        <span>恢复默认</span>
      </button>

      {configure}

      {restricted.length > 0 && (
        <p className="muted row-filtered m-0 mt-1 flex w-full items-center gap-1.5 border-t border-separator/70 pt-2 text-xs text-muted">
          <ShieldAlert className="h-3.5 w-3.5 shrink-0 text-accent" aria-hidden="true" />
          <span>
            你看到的数据已按你的数据权限过滤（
            {restricted.map(([d, v]) => `${dimName(d)}：${v.join('、') || '无'}`).join('；')}）。
          </span>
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
      className="filter dimension-filter relative"
      open={open}
      onToggle={(e) => setOpen((e.target as HTMLDetailsElement).open)}
    >
      <summary
        aria-label={`${name}：${summary}`}
        className={`inline-flex cursor-pointer list-none items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs transition-colors select-none ${
          selected.length > 0
            ? 'border-accent/40 bg-accent-soft/70 text-accent-soft-foreground'
            : 'border-border bg-field-background text-foreground hover:border-field-border-hover hover:bg-surface-secondary/60'
        }`}
      >
        <span className="text-muted">{name}</span>
        <strong className="max-w-[160px] truncate font-semibold">{summary}</strong>
        <ChevronDown
          className={`h-3.5 w-3.5 text-muted transition-transform ${open ? 'rotate-180' : ''}`}
          aria-hidden="true"
        />
      </summary>
      <div className="dropdown absolute top-full left-0 z-30 mt-1.5 flex min-w-[200px] max-h-64 flex-col gap-1 overflow-y-auto rounded-xl border border-border bg-overlay p-2 shadow-lg">
        {error && (
          <p role="alert" className="m-0 text-xs text-danger">
            {error}
          </p>
        )}
        {!values && !error && (
          <p role="status" className="m-0 px-2 py-1 text-xs text-muted">
            加载中…
          </p>
        )}
        {values && values.length === 0 && (
          <p className="muted m-0 px-2 py-1 text-xs text-muted">没有可选的值</p>
        )}
        {values?.map((v) => (
          <label
            key={v}
            className="check flex cursor-pointer items-center gap-2 rounded-lg px-2 py-1.5 text-xs text-foreground transition-colors hover:bg-surface-secondary"
          >
            <input
              type="checkbox"
              checked={selected.includes(v)}
              onChange={(e) =>
                onChange(e.target.checked ? [...selected, v] : selected.filter((x) => x !== v))
              }
            />
            <span className="truncate">{v}</span>
          </label>
        ))}
        {selected.length > 0 && (
          <button
            type="button"
            className="link mt-1 cursor-pointer border-0 border-t border-separator bg-transparent px-2 pt-2 pb-0.5 text-left text-xs font-medium text-accent hover:underline"
            onClick={() => onChange([])}
          >
            清除（全部）
          </button>
        )}
      </div>
    </details>
  )
}
