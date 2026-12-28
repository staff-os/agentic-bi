import { call } from './api'

export type CapacityKind = {
  kind: string
  total: number
  completed: number
  failed: number
  rejected: number
  timedOut: number
  cancelled: number
  waitedMs: number
  activeMs: number
  rows: number
}
export type Ticket = {
  ticket: string
  kind: string
  state: string
  stopping: boolean
  at: string
  waitMs: number
  runMs: number
  rows: number
}
export type QueryCapacity = {
  until: string
  tenantLimit: number
  queueLimit: number
  timeoutMs: number
  running: number
  waiting: number
  usage: CapacityKind[]
  recent: Ticket[]
}
const endpoint = '/api/v1/diagnostics/resources'
export const capacityApi = {
  read: (signal: AbortSignal) => call<QueryCapacity>(endpoint, { signal, cache: 'no-store' }),
  cancel: (id: string) =>
    call<undefined>(endpoint + '/' + encodeURIComponent(id) + '/cancel', { method: 'POST' }),
}
const labels: Record<string, string> = {
  SEMANTIC: '语义查询',
  PAGE: '整页取数',
  SNAPSHOT: '模型试算',
  ALL_ROWS: '全量核对',
  ANALYSIS: '分析台',
  VALUES: '维度取值',
  SQL: 'SQL 网关',
  RELATION: '关联校验',
  QUALITY: '质量检查',
  WAITING: '排队中',
  RUNNING: '执行中',
  DONE: '已完成',
  FAILED: '执行失败',
  REJECTED: '队列已满',
  TIMEOUT: '执行超时',
  QUEUE_TIMEOUT: '排队超时',
  CANCELLED: '已取消',
  LOST: '未收到结束状态',
  UNAVAILABLE: '调度不可用',
}
export const resourceLabel = (value: string) => labels[value] ?? '未知'
export const canCancel = (job: Ticket) =>
  !job.stopping && (job.state === 'RUNNING' || job.state === 'WAITING')
export const resourceState = (job: Ticket) =>
  job.stopping && job.state === 'RUNNING' ? '已请求取消' : resourceLabel(job.state)
