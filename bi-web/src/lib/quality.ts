/** A field that should have a value, with the share of rows that may miss one. */
export interface NullLimit {
  field: string
  maxPercent: number
}

/** What a dataset's data is checked for. */
export interface QualityRule {
  enabled: boolean
  nulls: NullLimit[]
  keys: string[]
  /** How far a day's rows may be from the recent days, in percent. */
  rowChange: number | null
}

export interface QualityFinding {
  id: string
  name: string
  outcome: 'PASS' | 'FAIL' | 'UNKNOWN'
  detail: string
}

export interface QualityResult {
  checkedAt: string
  day?: string | null
  rows: number
  findings: QualityFinding[]
  failing: string[]
  error?: string | null
}

export interface DatasetQuality {
  dataset: string
  rule: QualityRule
  /** Rows can be told apart by day, which comparing row counts needs. */
  dated: boolean
  fields: { key: string; name: string }[]
  result?: QualityResult | null
}

export interface QualitySummary {
  dataset: string
  failing: number
  checkedAt: string
}

export const OUTCOMES = {
  PASS: { label: '通过', tone: 'ok' },
  FAIL: { label: '未通过', tone: 'bad' },
  UNKNOWN: { label: '无法判断', tone: 'muted' },
} as const

/** Why a rule cannot be saved; null when it can. */
export function qualityProblem(r: QualityRule): string | null {
  if (r.enabled && r.nulls.length === 0 && r.keys.length === 0 && r.rowChange === null) {
    return '请至少设置一项检查'
  }
  if (r.nulls.some((n) => !Number.isInteger(n.maxPercent) || n.maxPercent < 0 || n.maxPercent > 99))
    return '空值率上限应为 0 到 99 的整数'
  if (r.keys.length > 5) return '主键最多由 5 个字段组成'
  if (r.rowChange === null) return null
  return Number.isInteger(r.rowChange) && r.rowChange >= 10 && r.rowChange <= 500
    ? null
    : '行数变化幅度应为 10 到 500 的整数'
}

/** The line above the findings. */
export function qualityLine(r: QualityResult): string {
  if (r.error) return `检查未完成：${r.error}`
  const what = r.day ? `${r.day} 的数据` : '整张表'
  return r.failing.length > 0
    ? `检查了${what}，${r.failing.length} 项未通过`
    : `检查了${what}，没有发现问题`
}
