import type { TableSummary } from './datasource'

export type TableLayer = 'fact' | 'ods' | 'other' | 'dim'
export type TableTypeFilter = 'ALL' | 'TABLE' | 'VIEW'
export type TableGroupMode = 'auto' | 'schema' | 'layer'
export type ResolvedGroupMode = 'schema' | 'layer'
export type TableLayerPreference = 'fact' | 'dim'

export interface TableTreeGroup {
  id: string
  label: string
  hint?: string
  kind: ResolvedGroupMode
  tables: TableSummary[]
}

export interface TableTreeResult {
  mode: ResolvedGroupMode
  canSwitchMode: boolean
  hasViews: boolean
  hasTables: boolean
  totalCount: number
  matchedCount: number
  groups: TableTreeGroup[]
}

export interface HighlightSegment {
  text: string
  match: boolean
}

const FACT_PREFIX = /^(fct|fact|dwd|dws|ads)_/i
const DIM_PREFIX = /^(dim|dmt)_/i
const ODS_PREFIX = /^(ods|stg|raw)_/i

const FACT_FIRST_ORDER: TableLayer[] = ['fact', 'ods', 'other', 'dim']
const DIM_FIRST_ORDER: TableLayer[] = ['dim', 'other', 'ods', 'fact']

const LAYER_LABELS: Record<TableLayer, string> = {
  fact: '事实表',
  ods: '贴源表',
  other: '其他表',
  dim: '维度表',
}

function layerHint(layer: TableLayer, prefer: TableLayerPreference): string {
  if (prefer === 'dim') {
    return {
      dim: '推荐作为维表',
      other: '业务表 / 视图',
      ods: 'ODS / 原始明细',
      fact: '事实表',
    }[layer]
  }
  return {
    fact: '推荐作为主表',
    ods: 'ODS / 原始明细',
    other: '业务表 / 视图',
    dim: '常用于后续关联',
  }[layer]
}

function layerOrder(prefer: TableLayerPreference): TableLayer[] {
  return prefer === 'dim' ? DIM_FIRST_ORDER : FACT_FIRST_ORDER
}

/** Unique stable identifier for a table within a data source. */
export function tableKey(t: Pick<TableSummary, 'schema' | 'name'>): string {
  return `${t.schema}.${t.name}`
}

/** Classifies a table into a warehouse layer from common naming prefixes. */
export function classifyTableLayer(name: string): TableLayer {
  if (FACT_PREFIX.test(name)) return 'fact'
  if (DIM_PREFIX.test(name)) return 'dim'
  if (ODS_PREFIX.test(name)) return 'ods'
  return 'other'
}

/** Sorts tables with preferred layer first, then alphabetically by name and schema. */
export function compareTablesForBase(
  a: TableSummary,
  b: TableSummary,
  prefer: TableLayerPreference = 'fact',
): number {
  const order = layerOrder(prefer)
  const rankDiff =
    order.indexOf(classifyTableLayer(a.name)) - order.indexOf(classifyTableLayer(b.name))
  if (rankDiff !== 0) return rankDiff
  const nameDiff = a.name.localeCompare(b.name)
  if (nameDiff !== 0) return nameDiff
  return a.schema.localeCompare(b.schema)
}

/** Case-insensitive match against table name, schema, qualified name, or remarks. */
export function matchesTableQuery(t: TableSummary, query: string): boolean {
  const needle = query.trim().toLowerCase()
  if (!needle) return true
  const schema = t.schema.toLowerCase()
  const name = t.name.toLowerCase()
  if (name.includes(needle) || schema.includes(needle)) return true
  if (`${schema}.${name}`.includes(needle)) return true
  return (t.remarks ?? '').toLowerCase().includes(needle)
}

/**
 * Builds collapsible tree groups for the dataset base-table picker.
 *
 * In `auto` mode:
 * - Multiple schemas -> group by Schema (preserving database namespace hierarchy).
 * - Single schema with 2+ warehouse layers -> group by Layer (fact / ods / other / dim).
 * - Otherwise -> single Schema group.
 */
export function buildTableTree(
  tables: TableSummary[],
  options: {
    query: string
    typeFilter: TableTypeFilter
    groupMode: TableGroupMode
    preferLayer?: TableLayerPreference
  },
): TableTreeResult {
  const prefer = options.preferLayer ?? 'fact'
  const distinctSchemas = new Set(tables.map((t) => t.schema || 'default'))
  const distinctLayers = new Set(tables.map((t) => classifyTableLayer(t.name)))
  const hasViews = tables.some((t) => t.type === 'VIEW')
  const hasTables = tables.some((t) => t.type === 'TABLE')
  const canSwitchMode = distinctSchemas.size > 1 && distinctLayers.size > 1

  const mode: ResolvedGroupMode =
    options.groupMode === 'auto'
      ? distinctSchemas.size > 1
        ? 'schema'
        : distinctLayers.size > 1
          ? 'layer'
          : 'schema'
      : options.groupMode

  const matched = tables
    .filter((t) => options.typeFilter === 'ALL' || t.type === options.typeFilter)
    .filter((t) => matchesTableQuery(t, options.query))
    .slice()
    .sort((a, b) => compareTablesForBase(a, b, prefer))

  let groups: TableTreeGroup[]
  if (mode === 'schema') {
    const bySchema = new Map<string, TableSummary[]>()
    for (const t of matched) {
      const schema = t.schema || 'default'
      const list = bySchema.get(schema)
      if (list) list.push(t)
      else bySchema.set(schema, [t])
    }
    groups = Array.from(bySchema.entries())
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([schema, list]) => ({
        id: `schema:${schema}`,
        label: schema,
        kind: 'schema' as const,
        tables: list,
      }))
  } else {
    const byLayer = new Map<TableLayer, TableSummary[]>()
    for (const t of matched) {
      const layer = classifyTableLayer(t.name)
      const list = byLayer.get(layer)
      if (list) list.push(t)
      else byLayer.set(layer, [t])
    }
    groups = layerOrder(prefer)
      .filter((layer) => byLayer.has(layer))
      .map((layer) => ({
        id: `layer:${layer}`,
        label: LAYER_LABELS[layer],
        hint: layerHint(layer, prefer),
        kind: 'layer' as const,
        tables: byLayer.get(layer) ?? [],
      }))
  }

  return {
    mode,
    canSwitchMode,
    hasViews,
    hasTables,
    totalCount: tables.length,
    matchedCount: matched.length,
    groups,
  }
}

/** Splits text into highlighted / plain segments for a case-insensitive substring query. */
export function splitHighlight(text: string, query: string): HighlightSegment[] {
  const needle = query.trim()
  if (!needle || !text) return [{ text, match: false }]
  const lower = text.toLowerCase()
  const target = needle.toLowerCase()
  const segments: HighlightSegment[] = []
  let cursor = 0
  while (cursor < text.length) {
    const idx = lower.indexOf(target, cursor)
    if (idx === -1) {
      segments.push({ text: text.slice(cursor), match: false })
      break
    }
    if (idx > cursor) {
      segments.push({ text: text.slice(cursor, idx), match: false })
    }
    segments.push({ text: text.slice(idx, idx + needle.length), match: true })
    cursor = idx + needle.length
  }
  return segments
}

/** Returns group ids that should initially be expanded when a table list loads. */
export function initialExpandedGroups(
  groups: TableTreeGroup[],
  selectedTableName: string,
  autoExpandLimit = 8,
): Set<string> {
  if (groups.length <= autoExpandLimit) {
    return new Set(groups.map((g) => g.id))
  }
  const open = new Set<string>()
  for (const g of groups.slice(0, 2)) {
    open.add(g.id)
  }
  if (selectedTableName) {
    const owner = groups.find((g) => g.tables.some((t) => t.name === selectedTableName))
    if (owner) open.add(owner.id)
  }
  return open
}
