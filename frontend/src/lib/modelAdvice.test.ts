import { expect, it } from 'vitest'
import {
  relationEvidence,
  suggestedChoices,
  type Advice,
  type SuggestedRelation,
} from './modelAdvice'
import type { DatasetSpec } from './dataset'
const safe: SuggestedRelation = {
  id: 'valid',
  table: 'dim_customer',
  role: '维表',
  keys: [],
  basis: '数据库外键',
  status: 'READY',
  reason: '',
  completed: true,
  unique: true,
  sampled: 8,
  matched: 8,
  nullRows: 0,
  elapsedMs: 12,
}
const plan: Advice = {
  signature: 's',
  kind: '明细事实表',
  grain: '订单行',
  grainBasis: '主键',
  timeField: 'dt',
  fields: [],
  metrics: [],
  warnings: [],
  relations: [safe],
}
const draft = { grain: '', timeField: null } as DatasetSpec
it('不覆盖既有粒度、时间字段，不默认采用有歧义的角色', () => {
  expect(suggestedChoices(plan, draft)).toEqual(['grain', 'time', 'join:valid'])
  expect(
    suggestedChoices(
      { ...plan, relations: [safe, { ...safe, id: 'other' }] },
      { ...draft, grain: '人工粒度', timeField: 'created' },
    ),
  ).toEqual([])
})
it('未完成、低匹配、空样本、空键、重复键不得预选', () => {
  for (const change of [
    { completed: false },
    { unique: false },
    { matched: 7 },
    { matched: 0, sampled: 0 },
    { nullRows: 1 },
    { status: 'BLOCKED' as const },
  ]) {
    expect(suggestedChoices({ ...plan, relations: [{ ...safe, ...change }] }, draft)).not.toContain(
      'join:valid',
    )
  }
  expect(relationEvidence({ ...safe, sampled: 0, matched: 0 })).toContain('无主表样本')
  expect(relationEvidence({ ...safe, unique: false })).toContain('不唯一')
  expect(relationEvidence(safe)).toContain('8/8')
})
