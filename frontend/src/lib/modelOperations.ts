import { call } from './api'

export interface AttemptStats {
  calls: number
  failures: number
  timeouts: number
  limited: number
  invalid: number
  rejected: number
  retries: number
  fallbacks: number
  backups: number
  reported: number
  tokens: number
  priced: number
  cost: number | null
  operations: number
  delivered: number
  perDelivery: number | null
  averageMs: number | null
  purposes: Record<string, number>
}
export interface ModelVersionRow {
  versionKey: string
  name: string
  origin: 'TENANT' | 'DEPLOYMENT' | 'VECTOR' | 'VECTOR_DEFAULT' | 'CHAT_TEST' | 'VECTOR_TEST'
  current: boolean
  price: { inputRate: number; outputRate: number; revision: number; startsAt: string } | null
  stats: AttemptStats
}
export interface ModelOperationsReport {
  hours: number
  from: string
  until: string
  summary: AttemptStats
  versions: ModelVersionRow[]
}

const path = '/api/v1/diagnostics/models'
export const loadModelReport = (hours: number, signal: AbortSignal) =>
  call<ModelOperationsReport>(path + '?hours=' + hours, { signal, cache: 'no-store' })
export const setModelPrice = (row: ModelVersionRow, inputRate: number, outputRate: number) =>
  call(path + '/prices', {
    method: 'PUT',
    body: JSON.stringify({
      versionKey: row.versionKey,
      revision: row.price?.revision ?? 0,
      inputRate,
      outputRate,
    }),
  })
export function money(value: number | null) {
  return value == null
    ? '未知'
    : '¥' + value.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 12 })
}
export function coverage(part: number, total: number) {
  return total ? part + ' / ' + total : '—'
}
export function transportFailures(stats: AttemptStats) {
  return stats.failures + stats.limited + stats.timeouts
}
