/** Usage rules: what data stewards tell the readers of figures. */

export type UsageLevel = 'BLOCK' | 'WARN' | 'NOTE'

/** What a result says about its own figures. */
export interface UsageNote {
  level: UsageLevel
  text: string
}

export interface UsageRuleDraft {
  text: string
  metrics: string[]
  dimensions: string[]
  from: string | null
  to: string | null
  level: UsageLevel
}

export interface UsageRule extends UsageRuleDraft {
  id: string
  updatedBy: string
}

export const USAGE_LEVELS: { value: UsageLevel; label: string; effect: string }[] = [
  { value: 'NOTE', label: '说明', effect: '显示在结果下方。' },
  { value: 'WARN', label: '提醒', effect: '显示在结果上方，导出和周报也会带上。' },
  { value: 'BLOCK', label: '拦截', effect: '不给出数字，只显示这段说明和可以改问的问题。' },
]

export function usageLevel(level: UsageLevel): string {
  return USAGE_LEVELS.find((l) => l.value === level)?.label ?? level
}

/** Texts shown above the figures. */
export function warningsOf(notes: UsageNote[] | undefined): string[] {
  return (notes ?? []).filter((n) => n.level !== 'NOTE').map((n) => n.text)
}

/** Texts shown below the figures. */
export function hintsOf(notes: UsageNote[] | undefined): string[] {
  return (notes ?? []).filter((n) => n.level === 'NOTE').map((n) => n.text)
}

/** Why a draft cannot be saved yet; null when it can. */
export function draftProblem(d: UsageRuleDraft): string | null {
  if (d.text.trim() === '') return '请填写说明内容'
  if (d.metrics.length === 0 && d.dimensions.length === 0) return '请至少选择一个指标或维度'
  if (d.level === 'BLOCK' && d.metrics.length === 0) return '拦截必须指定指标'
  if (d.from && d.to && d.to < d.from) return '结束日期不能早于开始日期'
  return null
}

/** The data days a rule is about. */
export function usagePeriod(r: { from: string | null; to: string | null }): string {
  if (r.from && r.to) return r.from === r.to ? r.from : `${r.from} 至 ${r.to}`
  if (r.from) return `${r.from} 起`
  if (r.to) return `截至 ${r.to}`
  return '不限'
}
