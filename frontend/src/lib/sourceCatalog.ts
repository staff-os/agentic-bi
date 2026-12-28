import type { DataSourceView, SourceStatus, SourceType, TypeView } from './datasource'

export const ISSUE_LABEL = {
  connection: '连接失败',
  sync: '同步失败',
  refresh: '刷新失败',
  untested: '未测试',
} as const
export type Issue = keyof typeof ISSUE_LABEL
export type SourceSort = 'name' | 'tables' | 'usageCount' | 'test' | 'sync'
export interface SourceCatalogState {
  q: string
  type: SourceType | ''
  status: SourceStatus | ''
  usage: '' | 'used' | 'unused'
  issue: Issue | '' | 'any'
  sort: SourceSort | null
  descending: boolean
  split: boolean
  limit: number
  selected: string | null
}

export const initialSourceCatalog: SourceCatalogState = {
  q: '',
  type: '',
  status: '',
  usage: '',
  issue: '',
  sort: null,
  descending: false,
  split: true,
  limit: 0,
  selected: null,
}

/** Connection, metadata and snapshot checks are independent. A new source isn't a failure. */
export function sourceIssues(row: DataSourceView): Issue[] {
  const issues: Issue[] = []
  if (row.status === 'FAILED') issues.push('connection')
  if (row.syncState === 'FAILED') issues.push('sync')
  if (row.refresh?.lastAt && !row.refresh.ok) issues.push('refresh')
  if (row.status === 'UNTESTED') issues.push('untested')
  return issues
}

export function sourceType(row: DataSourceView) {
  return row.connector ?? row.type
}

export function lastCheck(row: DataSourceView) {
  return row.type === 'FILE' ? null : row.lastTest?.testedAt
}

export function lastSync(row: DataSourceView) {
  return row.refresh?.lastAt ?? row.lastSync?.at
}

function sortValue(row: DataSourceView, sort: SourceSort) {
  switch (sort) {
    case 'tables':
      return row.lastSync?.tables
    case 'test':
      return lastCheck(row)
    case 'sync':
      return lastSync(row)
    default:
      return row[sort]
  }
}

export function filterSources(
  sources: DataSourceView[],
  types: TypeView[],
  state: SourceCatalogState,
) {
  const q = state.q.trim().toLowerCase()
  const options = new Map<SourceType, string>()
  for (const t of types) if (t.available) options.set(t.type, t.label)
  const counts = new Map<SourceType, number>()
  const issues = { connection: 0, sync: 0, refresh: 0, untested: 0, any: 0 }
  const shown = sources.filter((row) => {
    const type = sourceType(row)
    // Retain sources that are already configured even if their driver is no longer available.
    if (!options.has(type)) options.set(type, row.typeLabel)
    if (state.status && state.status !== row.status) return false
    if (state.usage && (state.usage === 'used') !== row.usageCount > 0) return false
    if (q && ![row.key, row.name, row.address].some((s) => s.toLowerCase().includes(q)))
      return false
    const inType = !state.type || type === state.type
    const hits = sourceIssues(row)
    const failed = hits.some((k) => k !== 'untested')
    if (inType) {
      for (const hit of hits) issues[hit]++
      if (failed) issues.any++
    }
    if (state.issue && !(state.issue === 'any' ? failed : hits.includes(state.issue))) return false
    counts.set(type, (counts.get(type) ?? 0) + 1)
    return inType
  })
  const { sort, descending } = state
  if (sort)
    shown.sort((a, b) => {
      const x = sortValue(a, sort),
        y = sortValue(b, sort)
      if (x == null || y == null) return Number(y != null) - Number(x != null)
      const delta =
        sort === 'name'
          ? a.name.localeCompare(b.name, 'zh-CN')
          : typeof x === 'number' && typeof y === 'number'
            ? x - y
            : Date.parse(String(x)) - Date.parse(String(y))
      return descending ? -delta : delta
    })
  const choices = Array.from(options, ([type, label]) => ({
    type,
    label,
    count: counts.get(type) ?? 0,
  }))
  return { shown, choices, issues }
}
