import {
  pruneDimensions,
  uniqueKey,
  type Calc,
  type CalcGroup,
  type DatasetSpec,
  type FieldSpec,
  type Issue,
  type Role,
} from './dataset'

/** Calculated fields (group fields included) one dataset may have. */
export const MAX_CALC_FIELDS = 50

/** The result of checking a calculated field on the server. */
export interface CalcCheck {
  type: string
  sensitivity: number
  samples: string[]
  masked: boolean
  issues: Issue[]
}

/** Rows in one group of a group field. */
export interface GroupCount {
  group: string
  rows: number
}

/** A function the expression language offers, with how to call it. */
export interface FunctionDoc {
  name: string
  signature: string
  help: string
}

export const FUNCTIONS: FunctionDoc[] = [
  { name: 'IF', signature: 'IF(条件, 成立时, 不成立时)', help: '按条件取两个值之一' },
  { name: 'CASE', signature: 'CASE WHEN 条件 THEN 值 … ELSE 值 END', help: '按多个条件取值' },
  { name: 'COALESCE', signature: 'COALESCE(a, b, …)', help: '取第一个不为空的值' },
  { name: 'ROUND', signature: 'ROUND(数字, 位数)', help: '四舍五入' },
  { name: 'ABS', signature: 'ABS(数字)', help: '绝对值' },
  { name: 'FLOOR', signature: 'FLOOR(数字)', help: '向下取整' },
  { name: 'CEIL', signature: 'CEIL(数字)', help: '向上取整' },
  { name: 'GREATEST', signature: 'GREATEST(a, b, …)', help: '最大的值' },
  { name: 'LEAST', signature: 'LEAST(a, b, …)', help: '最小的值' },
  { name: 'CONCAT', signature: 'CONCAT(a, b, …)', help: '把文本连在一起' },
  { name: 'UPPER', signature: 'UPPER(文本)', help: '转为大写' },
  { name: 'LOWER', signature: 'LOWER(文本)', help: '转为小写' },
  { name: 'TRIM', signature: 'TRIM(文本)', help: '去掉首尾空格' },
  { name: 'LENGTH', signature: 'LENGTH(文本)', help: '字符数' },
  { name: 'SUBSTR', signature: 'SUBSTR(文本, 开始, 长度)', help: '截取一段，开始位置从 1 算起' },
  { name: 'LEFT', signature: 'LEFT(文本, n)', help: '左边 n 个字符' },
  { name: 'RIGHT', signature: 'RIGHT(文本, n)', help: '右边 n 个字符' },
  { name: 'YEAR', signature: 'YEAR(日期)', help: '年份' },
  { name: 'QUARTER', signature: 'QUARTER(日期)', help: '季度' },
  { name: 'MONTH', signature: 'MONTH(日期)', help: '月份' },
  { name: 'DAY', signature: 'DAY(日期)', help: '日' },
  { name: 'DATEDIFF', signature: 'DATEDIFF(结束, 开始)', help: '相差的天数' },
]

/** Whether a field is computed rather than a column. */
export function isCalc(f: FieldSpec): boolean {
  return Boolean(f.calc)
}

/** One line describing how a calculated field is computed, for the field list. */
export function calcSummary(f: FieldSpec, fields: FieldSpec[]): string {
  const c = f.calc
  if (!c) return ''
  if (c.kind === 'expression') return `计算：${c.expression ?? ''}`
  const source = fields.find((x) => x.key === c.source)?.name ?? c.source ?? ''
  return c.mode === 'ranges'
    ? `分档：${source} → ${c.groups.length} 档`
    : `分组：${source} → ${c.groups.length} 组`
}

/** A calculated field on the base table, with no column. */
export function calcField(
  d: DatasetSpec,
  input: { key: string; name: string; role: Role; sensitivity: number; calc: Calc },
): FieldSpec {
  return {
    key: input.key,
    alias: d.base.alias,
    column: '',
    dataType: '',
    role: input.role,
    name: input.name,
    description: '',
    sensitivity: input.sensitivity,
    hidden: false,
    dimension: null,
    suspectedSensitive: false,
    calc: input.calc,
  }
}

/** An empty expression. */
export function expressionCalc(expression: string): Calc {
  return {
    kind: 'expression',
    expression,
    source: null,
    mode: null,
    groups: [],
    breaks: [],
    other: null,
  }
}

/**
 * Adds a calculated field, or replaces the one it was edited from. A dimension gets a dimension of
 * its own (kept when it already had one); a measure has none.
 */
export function upsertCalcField(
  d: DatasetSpec,
  field: FieldSpec,
  original: string | null,
  existingDimensions: string[],
): DatasetSpec {
  const before = original ? d.fields.find((f) => f.key === original) : undefined
  let next: FieldSpec = { ...field, dimension: null }
  let dimensions = d.dimensions
  if (field.role === 'DIMENSION') {
    const kept = before?.dimension ?? null
    if (kept) {
      next = { ...next, dimension: kept }
    } else {
      const key = uniqueKey(field.key, [...existingDimensions, ...d.dimensions.map((x) => x.key)])
      dimensions = [
        ...dimensions,
        { key, name: field.name, synonyms: [], type: 'NORMAL', parent: null, values: [] },
      ]
      next = { ...next, dimension: key }
    }
  }
  const fields = before ? d.fields.map((f) => (f.key === original ? next : f)) : [...d.fields, next]
  return pruneDimensions({ ...d, fields, dimensions })
}

/** Removes a calculated field and the dimension only it used. */
export function removeCalcField(d: DatasetSpec, key: string): DatasetSpec {
  return pruneDimensions({ ...d, fields: d.fields.filter((f) => f.key !== key) })
}

/** What uses a field: metrics, other calculated fields and the time field, in words. */
export function usersOf(d: DatasetSpec, key: string): string[] {
  const field = d.fields.find((f) => f.key === key)
  if (!field) return []
  const out: string[] = []
  for (const m of d.metrics) {
    const aggs = [m.aggregation, m.numerator, m.denominator]
    if (aggs.some((a) => a?.field === key) || m.filters.some((f) => f.field === key)) {
      out.push(`指标「${m.name}」`)
    }
  }
  const refs = [`[${key}]`, `[${field.name}]`]
  for (const f of d.fields) {
    if (f.key === key || !f.calc) continue
    const c = f.calc
    if (c.source === key || refs.some((r) => (c.expression ?? '').includes(r))) {
      out.push(`字段「${f.name}」`)
    }
  }
  if (d.timeField === key) out.push('主时间字段')
  return out
}

/** Inserts text at the caret (replacing the selection); returns the text and the new caret. */
export function insertAt(
  text: string,
  start: number,
  end: number,
  insert: string,
): { text: string; caret: number } {
  return { text: text.slice(0, start) + insert + text.slice(end), caret: start + insert.length }
}

/** Range boundaries typed as "100, 500", ascending; null when they are not numbers in order. */
export function parseBreaks(text: string): number[] | null {
  const parts = text
    .split(/[,，、\s]+/)
    .map((s) => s.trim())
    .filter(Boolean)
  if (parts.length === 0) return null
  const numbers = parts.map(Number)
  if (numbers.some((n) => !Number.isFinite(n))) return null
  for (let i = 1; i < numbers.length; i++) {
    if ((numbers[i] ?? 0) <= (numbers[i - 1] ?? 0)) return null
  }
  return numbers
}

/** Default names of the ranges the boundaries make: "< 100", "100–500", "≥ 500". */
export function rangeNames(breaks: number[]): string[] {
  if (breaks.length === 0) return []
  const names = [`< ${breaks[0]}`]
  for (let i = 1; i < breaks.length; i++) names.push(`${breaks[i - 1]}–${breaks[i]}`)
  names.push(`≥ ${breaks[breaks.length - 1]}`)
  return names
}

/** Puts a value in a group (taking it out of any other) or takes it out. */
export function toggleValue(
  groups: CalcGroup[],
  index: number,
  value: string,
  on: boolean,
): CalcGroup[] {
  return groups.map((g, i) => {
    const rest = g.values.filter((v) => v !== value)
    return i === index && on ? { ...g, values: [...rest, value] } : { ...g, values: rest }
  })
}

/** The values in no group. */
export function ungrouped(values: string[], groups: CalcGroup[]): string[] {
  const used = new Set(groups.flatMap((g) => g.values))
  return values.filter((v) => !used.has(v))
}

/** Whether a field is numeric enough to be split into ranges. */
export function numeric(f: FieldSpec): boolean {
  return f.role === 'MEASURE' || /INT|DEC|NUM|DOUBLE|FLOAT|REAL/i.test(f.dataType)
}
