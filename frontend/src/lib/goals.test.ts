import { amount as formatAmount } from './goalProgress'
import { describe, expect, it } from 'vitest'
import {
  actions,
  amountDiff,
  goalKey,
  pairAmounts,
  type GoalHistory,
  type GoalVersion,
} from './goals'
const version: GoalVersion = {
  revision: 2,
  workflowRev: 2,
  creator: 'sam',
  submittedBy: 'sam',
  state: 'SUBMITTED',
  kind: 'SET',
  reason: '业务调整',
  sourceBatch: 'v2',
}
const history: GoalHistory = {
  plan: {
    planId: 'p',
    month: '2026-11',
    metricKey: 'm',
    orgDimension: 'area',
    lockRev: 3,
    headEvent: 1,
    openRev: 2,
  },
  metricName: '金额',
  orgName: '组织',
  orgIds: [],
  manage: true,
  review: true,
  administer: true,
  grants: [],
  versions: [version],
  actions: [],
}

describe('月度目标版本', () => {
  it('提交人与录入者不能复核，过期修订不再显示流转按钮', () => {
    expect(actions(history, version, 'sam')).toEqual(['recall'])
    expect(actions(history, { ...version, creator: 'ada' }, 'ada')).toEqual([])
    expect(actions(history, version, 'ada')).toEqual(['approve', 'reject'])
    expect(actions(history, { ...version, revision: 1 }, 'ada')).toEqual([])
    expect(actions(history, { ...version, state: 'APPROVED' }, 'ada')).toEqual([
      'publish',
      'cancel',
    ])
  })
  it('使用人民币分比较大额目标，空组织不填零，组织编码保留前导零', () => {
    expect(amountDiff('9999999999999999999999.99', '9999999999999999999999.98')).toBe('+0.01')
    expect(amountDiff('0', '10.1')).toBe('−10.10')
    const a = { orgCode: '01', parentCode: '', amount: '0.00' }
    const b = { ...a, orgCode: '1', amount: '100' }
    const rows = pairAmounts([a], [b])
    expect(rows.map((r) => [r.org, r.diff])).toEqual([
      ['01', null],
      ['1', null],
    ])
    expect(pairAmounts([a], [{ ...a, parentCode: '汇总' }])[0]?.diff).toBe('归属变化')
  })
  it('千分位显示全额与差额均不转成浮点数', () => {
    expect(formatAmount('9999999999999999999999.99')).toBe('9,999,999,999,999,999,999,999.99')
    expect(formatAmount(amountDiff('1.01', '123456.02'))).toBe('−123,455.01')
  })
  it('幂等键是可传给 UUID 请求头的格式', () => {
    expect(goalKey()).toMatch(/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-8[a-f0-9]{3}-[a-f0-9]{12}$/)
  })
})
