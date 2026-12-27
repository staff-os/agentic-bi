import type { Workspace, Proposal } from './hints'
import type { CaliberReview } from './metrics'
import type { SettlementCard } from './types'

export const kinds = ['全部', '指标变更', '概念提案', '对话沉淀'] as const
export type Filter = (typeof kinds)[number]
export type Task = { id: string; title: string; author: string; time?: string | null } & (
  | { kind: '指标变更'; review: CaliberReview; card?: SettlementCard }
  | { kind: '对话沉淀'; card: SettlementCard }
  | { kind: '概念提案'; proposal: Proposal }
)

export function taskList(cards: SettlementCard[], reviews: CaliberReview[], w?: Workspace) {
  const tasks: Task[] = []
  const history: Task[] = []
  const versions = new Set(reviews.map((r) => r.caliberId))
  const linked = new Map<string, SettlementCard>()
  for (const card of cards) {
    const item: Task = {
      id: 'card:' + card.id,
      kind: '对话沉淀',
      card,
      title: card.title,
      author: card.proposedBy,
      time: card.createdAt,
    }
    if (card.status === 'PENDING') tasks.push(item)
    else {
      history.push(item)
      if (card.status === 'VERIFYING' || card.status === 'REVISED') {
        if (card.caliber) linked.set(card.caliber, card)
        if (card.status === 'VERIFYING' && (!card.caliber || !versions.has(card.caliber)))
          tasks.push(item)
      }
    }
  }
  for (const review of reviews) {
    // 沉淀转评审后只计一次，以服务端返回的口径版本标识关联。
    const card = linked.get(review.caliberId)
    tasks.push({
      id: 'metric:' + review.caliberId,
      kind: '指标变更',
      review,
      card,
      title: review.metricName + ' v' + review.version,
      author: review.proposedBy,
      time: review.submittedAt,
    })
  }
  if (w)
    for (const proposal of w.proposals) {
      if (proposal.state === 'READY' && proposal.base === w.version)
        tasks.push({
          id: 'proposal:' + proposal.id,
          kind: '概念提案',
          proposal,
          title: proposal.title,
          author: proposal.author,
          time: proposal.updatedAt,
        })
    }
  const stamp = (t: Task) => (t.time ? Date.parse(t.time) || 0 : 0)
  return { tasks: tasks.sort((a, b) => stamp(b) - stamp(a)), history }
}
