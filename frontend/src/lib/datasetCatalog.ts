import type { DatasetStatus, DatasetSummary, Options } from './dataset'
import {
  freshnessReach,
  throughText,
  type DatasetFreshness,
  type FreshnessStatus,
} from './freshness'
import type { QualitySummary } from './quality'

export type DatasetSort = 'name' | 'updatedAt' | 'latest'
export interface DatasetCatalogState {
  q: string
  source: string
  status: DatasetStatus | ''
  freshness: FreshnessStatus | ''
  attention: boolean
  split: boolean
  selected: string | null
  limit: number
  sort: DatasetSort | null
  descending: boolean
}

export const initialDatasetCatalog: DatasetCatalogState = {
  q: '',
  source: '',
  status: '',
  freshness: '',
  attention: false,
  split: true,
  selected: null,
  limit: 0,
  sort: null,
  descending: false,
}

export interface CatalogDataset extends DatasetSummary {
  sourceLabel: string
  freshness?: DatasetFreshness
  quality?: QualitySummary
}

export const freshnessLabels: Record<FreshnessStatus, string> = {
  FRESH: '正常',
  LATE: '延迟',
  UNKNOWN: '未知',
  UNDECLARED: '未声明',
}

export function hasIssue(d: CatalogDataset) {
  return d.status === 'FAILED' || d.freshness?.status === 'LATE' || d.quality?.outcome === 'FAIL'
}

export function sourceChoices(rows: CatalogDataset[]) {
  const names = new Map(rows.map((row) => [row.dataSource, row.sourceLabel]))
  const occurrences = new Map<string, number>()
  for (const label of names.values()) occurrences.set(label, (occurrences.get(label) ?? 0) + 1)
  return Array.from(names, ([key, label]) => ({
    key,
    label: occurrences.get(label) === 1 ? label : label + ' · ' + key,
  }))
}

/** Only join published checks to an active model. A failed draft can shadow a code-managed key. */
export function catalogDatasets(
  rows: DatasetSummary[],
  options: Options,
  freshness: DatasetFreshness[],
  quality: QualitySummary[],
): CatalogDataset[] {
  const sources = new Map(options.dataSources.map((s) => [s.key, s.name]))
  const times = new Map(freshness.map((f) => [f.dataset, f]))
  const checks = new Map(quality.map((q) => [q.dataset, q]))
  return rows.map((d) => {
    const active = d.status !== 'DRAFT' && d.status !== 'FAILED'
    return {
      ...d,
      sourceLabel: sources.get(d.dataSource) || d.dataSource,
      freshness: active ? times.get(d.key) : undefined,
      quality: active ? checks.get(d.key) : undefined,
    }
  })
}

export function datasetThrough(f: DatasetFreshness, full = false) {
  if (!f.latest) return f.status === 'LATE' ? '无数据' : f.statusLabel
  if (!full) return throughText(f)
  return f.latest + (f.latestAt ? ' ' + f.latestAt.slice(11, 16) : '')
}

function sortValue(row: CatalogDataset, sort: DatasetSort) {
  if (sort === 'name') return row.name
  if (sort === 'latest') return row.freshness?.latest ? freshnessReach(row.freshness) : null
  return row.updatedAt
}

export function filterDatasets(rows: CatalogDataset[], state: DatasetCatalogState) {
  const needle = state.q.trim().toLowerCase()
  const counts = new Map<string, number>()
  let issues = 0
  const shown = rows.filter((d) => {
    if (
      (state.status && d.status !== state.status) ||
      (state.freshness && d.freshness?.status !== state.freshness)
    )
      return false
    if (needle && ![d.name, d.key, d.baseTable].some((s) => s.toLowerCase().includes(needle)))
      return false
    const inSource = !state.source || d.dataSource === state.source
    const issue = hasIssue(d)
    if (issue && inSource) issues++
    if (state.attention && !issue) return false
    counts.set(d.dataSource, (counts.get(d.dataSource) ?? 0) + 1)
    return inSource
  })
  const { sort, descending } = state
  if (sort)
    shown.sort((a, b) => {
      const left = sortValue(a, sort),
        right = sortValue(b, sort)
      if (!left || !right) return Number(!!right) - Number(!!left)
      const delta =
        sort === 'updatedAt'
          ? Date.parse(left) - Date.parse(right)
          : left.localeCompare(right, 'zh-CN')
      return descending ? -delta : delta
    })
  return { shown, counts, issues }
}
