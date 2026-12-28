import { call } from './api'

export interface DeliveryKind {
  kind: string
  due: number
  manual: number
  waiting: number
  missed: number
  unstarted: number
  running: number
  skipped: number
  quiet: number
  review: number
  failed: number
  partial: number
  eligible: number
  onTime: number
  late: number
  unknown: number
}

export interface DeliveryChannelRow {
  channel: string
  items: number
  accepted: number
  attempts: number
  retrying: number
  failed: number
  recovered: number
  backlog: number
  oldestSeconds?: number | null
}

export interface DeliveryBatch {
  kind: string
  reference: string
  firedAt: string
  manual: boolean
  phase: string
  delivery: string
  requested: number
  accepted: number
  failed: number
  attempts: number
}

export interface DeliverySummary {
  from: string
  through: string
  deliveryMinutes: number
  due: number
  eligible: number
  onTime: number
  manual: number
  waiting: number
  missed: number
  unstarted: number
  unknown: number
  backlog: number
  oldestSeconds?: number | null
  tasks: DeliveryKind[]
  channels: DeliveryChannelRow[]
  recent: DeliveryBatch[]
}

export function readDelivery(hours: number, signal: AbortSignal) {
  return call<DeliverySummary>('/api/v1/diagnostics/delivery?hours=' + hours, {
    signal,
    cache: 'no-store',
  })
}

export function backlogAge(seconds?: number | null) {
  if (seconds == null) return '—'
  if (seconds < 60) return seconds + ' 秒'
  if (seconds < 3600) return Math.floor(seconds / 60) + ' 分钟'
  return Math.floor(seconds / 3600) + ' 小时 ' + Math.floor((seconds % 3600) / 60) + ' 分钟'
}

export function rate(onTime: number, eligible: number) {
  if (!eligible) return '—'
  return (onTime / eligible).toLocaleString('zh-CN', { style: 'percent', maximumFractionDigits: 1 })
}
