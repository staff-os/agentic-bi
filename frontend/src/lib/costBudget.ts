import { call } from './api'

export type BudgetPolicy = {
  revision: number
  enabled: boolean
  monthlyLimit: number
  warnPercent: number
  inputLimit: number
  outputLimit: number
  allowRules: boolean
}
export type BudgetSummary = {
  policy: BudgetPolicy
  period: string
  spent: number
  reserved: number
  remaining: number
  inFlight: number
  settled: number
  unknown: number
  blocked: number
  lastBlock: string
  status: 'OFF' | 'NORMAL' | 'WARNING' | 'EXHAUSTED' | 'UNCERTAIN'
}
const path = '/api/v1/diagnostics/budget'

export const readBudget = (signal: AbortSignal) =>
  call<BudgetSummary>(path, { signal, cache: 'no-store' })
export const setBudget = (policy: BudgetPolicy) =>
  call<BudgetSummary>(path, { method: 'PUT', body: JSON.stringify(policy) })
export function amount(n: number) {
  return '¥' + n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 12 })
}
export function budgetStatus(s: BudgetSummary['status']) {
  return {
    OFF: '未启用',
    NORMAL: '额度充足',
    WARNING: '达到预警线',
    EXHAUSTED: '额度已用尽',
    UNCERTAIN: '用量待核实，已暂停调用',
  }[s]
}
export function blockedReason(code: string) {
  const labels: Record<string, string> = {
    NO_PRICE: '当前版本未定价',
    UNKNOWN_USAGE: '用量待核实',
    UNBOUNDED: '客户端不支持输出上限',
    INPUT_LIMIT: '输入超过单次上限',
    LIMIT: '剩余额度不足以预留',
  }
  return labels[code] ?? '暂无'
}
