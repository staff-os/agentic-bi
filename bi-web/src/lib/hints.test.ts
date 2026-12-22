import { expect, it } from 'vitest'
import { lines, problem, canApprove, type Proposal, type Workspace, type HintReplay } from './hints'

const concept = {
  id: '',
  name: '结余',
  metric: 'stock_qty',
  source: '盘点说明',
  definition: '实际件数',
  enabled: true,
  phrases: ['尾仓量'],
  positive: ['上周尾仓量'],
  negative: ['上周尾仓量金额'],
}
it('例题保留顺序，拦截冲突和空反例', () => {
  expect(lines(' 甲 \r\n\n乙')).toEqual(['甲', '乙'])
  expect(problem(concept)).toBe('')
  expect(problem({ ...concept, positive: ['上周库存'] })).toContain('触发短语')
  expect(problem({ ...concept, negative: [] })).toContain('反例')
  expect(problem({ ...concept, negative: concept.positive })).toContain('冲突')
  expect(problem({ ...concept, phrases: ['ＡＢ', 'ab'] })).toContain('重复')
  expect(problem({ ...concept, phrases: ['.*'] })).toContain('文字')
})
it('只允许另一人审批本版本匹配且通过的运行', () => {
  const proposal = { id: 'p', author: 'sam', state: 'READY', base: 2, runId: 'r' } as Proposal
  const workspace = { user: 'ada', version: 2 } as Workspace
  const replay = { id: 'r', passed: true, proposal: 'p' } as HintReplay
  expect(canApprove(proposal, workspace, replay)).toBe(true)
  expect(canApprove(proposal, { ...workspace, user: 'sam' }, replay)).toBe(false)
  expect(canApprove(proposal, { ...workspace, version: 3 }, replay)).toBe(false)
  expect(canApprove(proposal, workspace, { ...replay, id: 'old' })).toBe(false)
  expect(canApprove(proposal, workspace, { ...replay, passed: false })).toBe(false)
  expect(canApprove(proposal, workspace)).toBe(false)
})
