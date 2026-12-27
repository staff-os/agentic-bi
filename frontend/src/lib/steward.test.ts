import { expect, it } from 'vitest'
import { taskList } from './steward'
import type { Workspace } from './hints'
import type { CaliberReview } from './metrics'
import type { SettlementCard } from './types'

const card = { id: 'a', title: '退款', caliber: 'refund@v2', status: 'VERIFYING' } as SettlementCard
const review = {
  metricName: '退款',
  version: 2,
  caliberId: 'refund@v2',
  submittedAt: '2026-06-08T03:00:00Z',
} as CaliberReview

it('同一版本的评审与沉淀只计一次，保留原卡片，标题相同的另一版本不合并', () => {
  const { tasks, history } = taskList(
    [card],
    [review, { ...review, caliberId: 'refund@v3', version: 3 }],
  )
  expect(tasks).toHaveLength(2)
  expect(tasks[0]).toMatchObject({ kind: '指标变更', card, review })
  expect(tasks[1]).toHaveProperty('card', undefined)
  expect(history[0]).toMatchObject({ card })
})

it('没有对应评审时保留待确认和待批准卡片，已退回、已生效和已修改的旧卡片只能从记录查看', () => {
  const entries = [
    'PENDING',
    'VERIFYING',
    'ACTIVE',
    'REJECTED',
    'REVISED',
    'DRAFT',
    'ROLLED_BACK',
  ].map((status, i) => ({ ...card, status, id: String(i) }))
  const { tasks, history } = taskList(entries, [])
  expect(tasks.map((t) => t.id)).toEqual(['card:0', 'card:1'])
  expect(history.map((t) => t.id)).toEqual([
    'card:1',
    'card:2',
    'card:3',
    'card:4',
    'card:5',
    'card:6',
  ])
})
it('只汇入当前版本待审批提案，跨类型按时间倒序，缺失时间排在最后', () => {
  const w = {
    version: 5,
    proposals: [
      { id: 'p', base: 5, state: 'READY', updatedAt: '2026-06-08T12:00:00+08:00' },
      { id: 'old', base: 4, state: 'READY' },
      { id: 'draft', base: 5, state: 'DRAFT' },
    ],
  } as Workspace
  expect(taskList([{ ...card, status: 'PENDING' }], [review], w).tasks.map((t) => t.id)).toEqual([
    'proposal:p',
    'metric:refund@v2',
    'card:a',
  ])
})
