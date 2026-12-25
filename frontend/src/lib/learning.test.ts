import { it, expect, vi } from 'vitest'
import {
  differenceAdvice,
  eligible,
  formatDifferenceEntry,
  learningApi,
  type GapItem,
} from './learning'
import type { SemanticQuery } from './dashboard'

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
it('查询编辑差异上报与聚合列表走脱敏接口并正确格式化标签', async () => {
  const call = vi.fn()
  const api = learningApi(call)
  const q = { version: 'semq/v1', metrics: [{ metric: 'gmv' }] } as SemanticQuery
  await api.recordQueryDifference({ datasetKey: 'ds_trade', original: q, edited: q })
  expect(call).toHaveBeenCalledWith('/api/v1/semantic/query-differences', {
    method: 'POST',
    body: JSON.stringify({ datasetKey: 'ds_trade', original: q, edited: q }),
  })
  await api.listQueryDifferences(90, 20)
  expect(call).toHaveBeenCalledWith('/api/v1/semantic/query-differences?days=90&limit=20')
  expect(
    formatDifferenceEntry({ kind: 'FILTER_ADDED', fieldKey: 'is_test:eq', summary: '+is_test:eq' }),
  ).toBe('补充过滤条件（+is_test:eq）')
})
it('编辑差异按内容给出下一步，处理时只提交归组标识', async () => {
  const entry = (kind: 'FILTER_ADDED' | 'METRIC_REPLACED' | 'TIME_CHANGED') => ({
    kind,
    fieldKey: 'x',
    summary: 'x',
  })
  expect(differenceAdvice([entry('FILTER_ADDED')])).toContain('修改口径')
  expect(differenceAdvice([entry('FILTER_ADDED'), entry('METRIC_REPLACED')])).toContain('业务词义')
  expect(differenceAdvice([entry('TIME_CHANGED')])).toContain('忽略')
  const call = vi.fn()
  const item = { signature: 's', datasetKey: 'd', metricKeys: 'gmv', occurrences: 3 }
  await learningApi(call).reviewQueryDifference(item, 'IGNORED')
  expect(call).toHaveBeenCalledWith('/api/v1/semantic/query-differences/review', {
    method: 'POST',
    body: '{"signature":"s","datasetKey":"d","metricKeys":"gmv","state":"IGNORED"}',
  })
})
