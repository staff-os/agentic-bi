/** Changes to the semantic layer proposed in conversations, and how a steward decides on them. */

export type SettlementStatus = 'PENDING' | 'VERIFYING' | 'ACTIVE' | 'REJECTED'

/** One known question whose reading changes. */
export interface CheckCase {
  question: string
  before: string
  after: string
}

/** What an alias would do to questions people are known to ask. */
export interface CheckReport {
  modelVersion: number
  blockers: string[]
  warnings: string[]
  total: number
  covering: number
  fixed: number
  broken: CheckCase[]
  changed: CheckCase[]
  checkedAt: string
}

export interface SettlementCard {
  id: string
  type: string
  status: SettlementStatus
  title: string
  proposal: Record<string, string>
  /** Null once the conversation it came from is deleted. */
  evidence: string | null
  people: number
  times: number
  proposedBy: string
  caliber: string | null
  check: CheckReport | null
  reviewedBy: string | null
  reviewNote: string | null
}

const STATUS: Record<SettlementStatus, string> = {
  PENDING: '待确认',
  VERIFYING: '指标评审中',
  ACTIVE: '已生效',
  REJECTED: '已驳回',
}

export function settlementStatus(status: SettlementStatus): string {
  return STATUS[status] ?? status
}

export function isAlias(card: SettlementCard): boolean {
  return card.type === 'DIMENSION_VALUE_ALIAS'
}

/** Where the statement was made, e.g. {@code 3 人在 4 个会话中提到}. */
export function mentioned(card: SettlementCard): string {
  return card.times > 1 ? `${card.people} 人在 ${card.times} 个会话中提到` : ''
}

/** The result of a check in one line. */
export function checkSummary(r: CheckReport): string {
  if (r.blockers.length > 0) return '不能生效'
  const parts = [`对比 ${r.total} 道已知问题`]
  if (r.fixed > 0) parts.push(`${r.fixed} 道改对`)
  parts.push(r.warnings.length > 0 ? `${r.warnings.length} 项需要核对` : '没有发现问题')
  return parts.join('，')
}

/** What the steward can do with an alias now. */
export function aliasStep(card: SettlementCard): 'check' | 'blocked' | 'explain' | 'ready' {
  if (!card.check) return 'check'
  if (card.check.blockers.length > 0) return 'blocked'
  return card.check.warnings.length > 0 ? 'explain' : 'ready'
}
