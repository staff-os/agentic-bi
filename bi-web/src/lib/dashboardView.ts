import type { DashboardSpec, DrillStep, FilterState, TimeRange, Widget } from './dashboard'
import { linkableDimensions } from './dashboard'
import { earliestOf, throughText, type DataFreshness } from './freshness'
import type { Catalog } from './types'

// ------------------------------------------------------------------ automatic reload

/** The offered reload intervals in minutes; 0 is off. */
export const AUTO_REFRESH: { minutes: number; label: string }[] = [
  { minutes: 0, label: '关闭' },
  { minutes: 5, label: '每 5 分钟' },
  { minutes: 15, label: '每 15 分钟' },
  { minutes: 30, label: '每 30 分钟' },
  { minutes: 60, label: '每 60 分钟' },
]

/** 「每 15 分钟自动刷新」, or null when off. */
export function autoRefreshLabel(minutes: number | undefined): string | null {
  return minutes && minutes > 0 ? `每 ${minutes} 分钟自动刷新` : null
}

/** Whether an automatic reload is due: on, at least one interval since the last one. */
export function reloadDue(minutes: number | undefined, last: Date, now: Date): boolean {
  return !!minutes && minutes > 0 && now.getTime() - last.getTime() >= minutes * 60_000
}

// ------------------------------------------------------------------ drill-down

/** The most steps a drill-down takes, as the server allows. */
export const MAX_DRILL = 3

/** Kinds whose values can be clicked: bars, lines over a dimension and tables. */
const DRILLABLE = new Set<Widget['kind']>(['bar', 'line', 'table'])

/** Dimensions one level finer than `dimension` (whose parent it is). */
export function childrenOf(
  catalog: Catalog | null,
  dimension: string,
): { key: string; name: string }[] {
  return (catalog?.dimensions ?? [])
    .filter((d) => d.parent === dimension)
    .map((d) => ({ key: d.key, name: d.name }))
}

/**
 * Where a click on `dimension` can drill: the widget shows that dimension now (its own query's,
 * or the last step's child), the path has room, and the semantic layer has a finer dimension.
 */
export function drillTargets(
  catalog: Catalog | null,
  widget: Widget,
  path: DrillStep[],
  dimension: string,
): { key: string; name: string }[] {
  if (!DRILLABLE.has(widget.kind) || path.length >= MAX_DRILL) return []
  const last = path[path.length - 1]
  const showing =
    last !== undefined
      ? last.to
      : widget.query?.dimensions.some((d) => d.dimension === dimension)
        ? dimension
        : null
  if (showing !== dimension) return []
  return childrenOf(catalog, dimension)
}

/** The path after one more step. */
export function drillDown(
  path: DrillStep[],
  dimension: string,
  value: string,
  to: string,
): DrillStep[] {
  return [...path, { dimension, value, to }]
}

/** The page's drill state with one widget's path replaced (an empty path removes it). */
export function withDrill(
  drill: Record<string, DrillStep[]> | undefined,
  widget: string,
  path: DrillStep[],
): Record<string, DrillStep[]> {
  const others = Object.entries(drill ?? {}).filter(([w]) => w !== widget)
  return Object.fromEntries(path.length === 0 ? others : [...others, [widget, path]])
}

/** Breadcrumb parts: 「大区：全部」, then each clicked value. */
export function breadcrumb(
  catalog: Catalog | null,
  path: DrillStep[],
): { label: string; depth: number }[] {
  const first = path[0]
  if (!first) return []
  const name = catalog?.dimensions.find((d) => d.key === first.dimension)?.name ?? first.dimension
  return [
    { label: `${name}：全部`, depth: 0 },
    ...path.map((s, i) => ({ label: s.value, depth: i + 1 })),
  ]
}

// ------------------------------------------------------------------ data through

/** The dashboard's 数据截至 line from the widgets loaded so far. */
export interface FreshnessSummary {
  /** How far the dataset that reaches least far goes, e.g. 12-14 or 12-14 09:00. */
  through: string | null
  /** Datasets behind their rule, once each. */
  late: DataFreshness[]
  /** Every dataset with its date, for the hover text. */
  detail: string
}

export function freshnessSummary(lists: DataFreshness[][]): FreshnessSummary | null {
  const byDataset = new Map<string, DataFreshness>()
  for (const list of lists) for (const f of list) byDataset.set(f.dataset, f)
  if (byDataset.size === 0) return null
  const all = [...byDataset.values()]
  const earliest = earliestOf(all)
  return {
    through: earliest && throughText(earliest),
    late: all.filter((f) => f.status === 'LATE'),
    detail: all
      .map(
        (f) =>
          `${f.name}：${f.latest ? [f.latest, f.latestAt?.slice(11, 16)].filter(Boolean).join(' ') : '未知'}`,
      )
      .join('\n'),
  }
}

// ------------------------------------------------------------------ links

/** The viewer's state as a link parameter; only what differs from the defaults. */
interface ViewParam {
  t?: TimeRange
  d?: Record<string, string[]>
  l?: Record<string, string[]>
  x?: Record<string, { dimension: string; value: string }[]>
}

/** The longest view parameter a link carries. */
export const MAX_VIEW = 4000

function toBase64Url(text: string): string {
  const bytes = new TextEncoder().encode(text)
  let binary = ''
  bytes.forEach((b) => (binary += String.fromCharCode(b)))
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

function fromBase64Url(text: string): string {
  const b64 = text.replace(/-/g, '+').replace(/_/g, '/')
  const binary = atob(b64 + '='.repeat((4 - (b64.length % 4)) % 4))
  return new TextDecoder().decode(Uint8Array.from(binary, (c) => c.charCodeAt(0)))
}

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b)

/**
 * The view parameter for the current state, `''` when it is the dashboard's default, or null
 * when it is too long for a link.
 */
export function encodeView(state: FilterState, spec: DashboardSpec): string | null {
  const view: ViewParam = {}
  if (state.time && !same(state.time, spec.filters.time?.default)) view.t = state.time
  const dims: Record<string, string[]> = {}
  for (const f of spec.filters.dimensions) {
    const v = state.dimensions[f.dimension]
    if (v && !same(v, f.default)) dims[f.dimension] = v
  }
  if (Object.keys(dims).length > 0) view.d = dims
  if (Object.keys(state.linkage).length > 0) view.l = state.linkage
  const drill = Object.entries(state.drill ?? {}).filter(([, p]) => p.length > 0)
  if (drill.length > 0) {
    view.x = Object.fromEntries(
      drill.map(([w, p]) => [w, p.map((s) => ({ dimension: s.dimension, value: s.value }))]),
    )
  }
  if (Object.keys(view).length === 0) return ''
  const encoded = toBase64Url(JSON.stringify(view))
  return encoded.length > MAX_VIEW ? null : encoded
}

const isStrings = (v: unknown): v is string[] =>
  Array.isArray(v) && v.every((x) => typeof x === 'string')

const isRecord = (v: unknown): v is Record<string, unknown> =>
  typeof v === 'object' && v !== null && !Array.isArray(v)

const RANGE_KEYS = new Set(['relative', 'n', 'start', 'end'])

/**
 * The state a link's view parameter describes on this dashboard. Parts that no longer fit (a
 * filter or widget removed since, a malformed value) are dropped and reported.
 */
export function decodeView(
  param: string,
  spec: DashboardSpec,
  base: FilterState,
): { state: FilterState; dropped: boolean } {
  let raw: unknown
  try {
    raw = JSON.parse(fromBase64Url(param))
  } catch {
    return { state: base, dropped: true }
  }
  if (!isRecord(raw)) return { state: base, dropped: true }
  let dropped = false
  const state: FilterState = {
    time: base.time,
    dimensions: { ...base.dimensions },
    linkage: {},
    drill: {},
  }
  for (const key of Object.keys(raw)) if (!['t', 'd', 'l', 'x'].includes(key)) dropped = true

  const t = raw.t
  if (t !== undefined) {
    if (spec.filters.time && isRecord(t) && Object.keys(t).every((k) => RANGE_KEYS.has(k))) {
      state.time = t as TimeRange
    } else dropped = true
  }
  const filters = new Set(spec.filters.dimensions.map((f) => f.dimension))
  if (raw.d !== undefined) {
    if (!isRecord(raw.d)) dropped = true
    else
      for (const [k, v] of Object.entries(raw.d)) {
        if (filters.has(k) && isStrings(v)) state.dimensions[k] = v
        else dropped = true
      }
  }
  const linkable = linkableDimensions(spec)
  if (raw.l !== undefined) {
    if (!isRecord(raw.l)) dropped = true
    else
      for (const [k, v] of Object.entries(raw.l)) {
        if (linkable.has(k) && isStrings(v)) state.linkage[k] = v
        else dropped = true
      }
  }
  const widgets = new Set(spec.widgets.filter((w) => w.kind !== 'text').map((w) => w.id))
  if (raw.x !== undefined) {
    if (!isRecord(raw.x)) dropped = true
    else
      for (const [w, p] of Object.entries(raw.x)) {
        const steps = Array.isArray(p)
          ? p.filter(
              (s): s is DrillStep =>
                isRecord(s) && typeof s.dimension === 'string' && typeof s.value === 'string',
            )
          : []
        if (
          widgets.has(w) &&
          Array.isArray(p) &&
          steps.length === p.length &&
          steps.length <= MAX_DRILL
        ) {
          if (steps.length > 0) state.drill = { ...state.drill, [w]: steps }
        } else dropped = true
      }
  }
  return { state, dropped }
}

/** A link that opens the dashboard with a view: `…?dashboard=db_x&view=…`. */
export function dashboardLink(base: string, id: string, view: string): string {
  const q = new URLSearchParams({ dashboard: id })
  if (view) q.set('view', view)
  return `${base}?${q.toString()}`
}

/** The dashboard and view a page address asks for. */
export function linkTarget(search: string): { dashboard: string; view: string | null } | null {
  const q = new URLSearchParams(search)
  const dashboard = q.get('dashboard')
  return dashboard ? { dashboard, view: q.get('view') } : null
}

// ------------------------------------------------------------------ export

/** The body of an export request: the current filters and every widget's drill-down. */
export function exportRequest(state: FilterState, draft: boolean): Record<string, unknown> {
  const body: Record<string, unknown> = { dimensions: state.dimensions, linkage: state.linkage }
  if (state.time) body.time = state.time
  if (draft) body.draft = true
  const drill = Object.entries(state.drill ?? {}).filter(([, p]) => p.length > 0)
  if (drill.length > 0) {
    body.drill = Object.fromEntries(
      drill.map(([w, p]) => [w, p.map((s) => ({ dimension: s.dimension, value: s.value }))]),
    )
  }
  return body
}

/** The file name a Content-Disposition header gives, preferring the UTF-8 form. */
export function fileNameOf(header: string | null, fallback: string): string {
  if (!header) return fallback
  const star = /filename\*=UTF-8''([^;]+)/i.exec(header)
  if (star) {
    try {
      return decodeURIComponent(star[1] ?? '')
    } catch {
      return fallback
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header)
  return plain?.[1] ?? fallback
}
