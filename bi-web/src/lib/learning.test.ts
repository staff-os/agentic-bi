import { it, expect, vi } from 'vitest'
import { eligible, learningApi, type GapItem } from './learning'
it('无纠正、意见冲突或已有提案时不能采纳', () => {
  const g = { state: 'READY', corrections: 1, suggestion: { name: '尾仓数' } } as GapItem
  expect(eligible(g)).toBe(true)
  expect(eligible({ ...g, corrections: 0 })).toBe(false)
  expect(eligible({ ...g, state: 'CONFLICT' })).toBe(false)
  expect(eligible({ ...g, state: 'PROPOSED' })).toBe(false)
})
it('采纳仅提交服务端候选标识和父版本', async () => {
  const call = vi.fn()
  const api = learningApi(call)
  await api.adopt('group', 3)
  expect(call).toHaveBeenCalledWith('/api/v1/semantic/knowledge-gaps/group/adopt', {
    method: 'POST',
    body: '{"base":3}',
  })
})
