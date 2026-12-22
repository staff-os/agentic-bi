/** Modeling hints: joins by value, look-alike tables, changed data and drafted texts. */
import { updateDimension, updateField, type DatasetSpec } from './dataset'

export interface JoinOption {
  table: string
  remarks: string | null
  baseColumn: string
  lookupColumn: string
  sampled: number
  matched: number
  matchRate: number
  examples: string[]
}

export interface JoinOptions {
  options: JoinOption[]
  unchecked: number
}

export interface SimilarTable {
  schema: string
  name: string
  remarks: string | null
  copy: boolean
  rows: number | null
  latest: string | null
  shared: number
  missing: string[]
  extra: string[]
}

export interface SimilarTables {
  copy: boolean
  rows: number | null
  latest: string | null
  total: number
  tables: SimilarTable[]
}

export interface ReviewFinding {
  id: string
  kind: 'TYPE' | 'VALUE'
  target: string
  name: string
  was: string
  now: string
}

export interface DatasetReview {
  findings: ReviewFinding[]
  checkedAt: string | null
}

export interface DraftWord {
  text: string
  blockers: string[]
  warnings: string[]
}

export interface FieldDraft {
  field: string
  name: string
  description: string
  dimension: string | null
  synonyms: DraftWord[]
}

export interface DescriptionDrafts {
  drafts: FieldDraft[]
  sent: number
  withheld: string[]
  remaining: number
  note: string | null
}

/** What the steward picked for a field. */
export interface DraftPick {
  field: string
  description: string | null
  dimension: string | null
  synonyms: string[]
}

export function joinMatchText(o: JoinOption): string {
  return `${(o.matchRate * 100).toFixed(1)}%（${o.matched}/${o.sampled} 个取值）`
}

export function sizeText(t: Pick<SimilarTable, 'rows' | 'latest'>): string {
  const rows = t.rows === null ? '行数未知' : `${t.rows.toLocaleString('zh-CN')} 行`
  return t.latest ? `${rows}，数据到 ${t.latest.slice(0, 10)}` : rows
}

/** The columns only one of two tables has, a few of them by name. */
export function columnsText(columns: string[]): string {
  if (columns.length === 0) return '—'
  const shown = columns.slice(0, 5).join('、')
  return columns.length > 5 ? `${shown} 等 ${columns.length} 个` : shown
}

/** Findings the draft on screen does not cover yet. */
export function openFindings(d: DatasetSpec, findings: ReviewFinding[]): ReviewFinding[] {
  return findings.filter((f) =>
    f.kind === 'TYPE'
      ? d.fields.some((x) => x.key === f.target && x.dataType !== f.now)
      : d.dimensions.some((x) => x.key === f.target && x.values.every((v) => v.value !== f.now)),
  )
}

export function findingText(f: ReviewFinding): string {
  return f.kind === 'TYPE'
    ? `字段「${f.name}」的类型由 ${f.was} 变为 ${f.now}`
    : `维度「${f.name}」出现未登记的取值「${f.now}」`
}

/** Takes a finding into the draft: the new type of a field, or a new value of a dimension. */
export function acceptFinding(d: DatasetSpec, f: ReviewFinding): DatasetSpec {
  if (f.kind === 'TYPE') return updateField(d, f.target, { dataType: f.now })
  const dimension = d.dimensions.find((x) => x.key === f.target)
  if (!dimension) return d
  return updateDimension(d, f.target, {
    values: [...dimension.values, { value: f.now, aliases: [] }],
  })
}

/** Writes the picked texts into the draft; synonyms are added to those already there. */
export function applyDrafts(d: DatasetSpec, picks: DraftPick[]): DatasetSpec {
  return picks.reduce((spec, p) => {
    let next = spec
    if (p.description?.trim()) {
      next = updateField(next, p.field, { description: p.description.trim() })
    }
    const own = next.dimensions.find((x) => x.key === p.dimension)
    if (own && p.synonyms.length > 0) {
      next = updateDimension(next, own.key, {
        synonyms: [...new Set([...own.synonyms, ...p.synonyms])],
      })
    }
    return next
  }, d)
}
