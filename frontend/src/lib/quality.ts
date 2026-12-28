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
  ruleRev?: number
  appliedSeq?: number
  /** Rows can be told apart by day, which comparing row counts needs. */
  dated: boolean
  fields: { key: string; name: string }[]
  result?: QualityResult | null
}

/** 只描述本次查询覆盖的检查范围，不能据此推断全表质量。 */
export interface QueryQuality {
  outcome: 'PASS' | 'FAIL' | 'UNKNOWN' | 'UNCHECKED'
  coverage: 'FULL' | 'PARTIAL' | 'UNKNOWN' | 'NONE'
  checkedDays?: number
  requestedDays?: number
  lastCheckedDay?: string
  decision: 'NOTICE' | 'HOLD'
  reasons: string[]
}

export interface QualitySummary {
  dataset: string
  outcome: QualityFinding['outcome']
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

export const QUALITY_MODES = {
  NOTICE: '只提示',
  HOLD_CRITICAL: '严重检查未通过时暂停',
  REQUIRE_FULL: '仅完整通过时允许自动结论',
}
export interface QualityPolicy {
  rev: number
  mode: keyof typeof QUALITY_MODES
  severityByRule: Record<string, 'WARNING' | 'CRITICAL'>
}

export function needsAttention(q?: QueryQuality | null) {
  return (
    !!q &&
    (q.decision === 'HOLD' ||
      q.outcome === 'FAIL' ||
      q.outcome === 'UNKNOWN' ||
      q.coverage === 'PARTIAL')
  )
}

export function qualityText(q: QueryQuality) {
  const text = {
    UNCHECKED: '未启用质量检查',
    UNKNOWN: '暂时无法核实数据质量',
    FAIL: '数据质量检查未通过',
    PASS: q.coverage === 'FULL' ? '已配置的主表检查通过' : '仅已检查的部分通过',
  }[q.outcome]
  const parts = [text]
  if (q.coverage === 'PARTIAL') {
    parts.push(
      q.checkedDays != null && q.requestedDays != null
        ? `仅检查了 ` + q.requestedDays + ' 天中的 ' + q.checkedDays + ' 天'
        : '只覆盖部分日期或数据',
    )
  } else if (q.coverage === 'NONE' && q.outcome !== 'UNCHECKED')
    parts.push('本期没有适用的检查记录')
  if (q.reasons.includes('SOURCE_CHANGED')) parts.push('取数后数据版本已变化')
  if (q.reasons.includes('UNRESOLVED_CRITICAL')) parts.push('严重问题尚未解除')
  if (q.decision === 'HOLD') parts.push('暂停自动结论和异常状态变更')
  if (q.lastCheckedDay) parts.push('最近检查的业务日 ' + q.lastCheckedDay)
  return parts.join('，')
}
