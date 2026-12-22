import { describe, expect, it } from 'vitest'
import {
  aliasStep,
  checkSummary,
  mentioned,
  isAlias,
  settlementStatus,
  sourceOf,
  type CheckReport,
  type SettlementCard,
} from './settlement'

const report: CheckReport = {
  modelVersion: 3,
  blockers: [],
  warnings: [],
  total: 12,
  covering: 4,
  fixed: 0,
  broken: [],
  changed: [],
  checkedAt: '2026-12-15T02:00:00Z',
}

const card: SettlementCard = {
  id: 'c1',
  type: 'DIMENSION_VALUE_ALIAS',
  status: 'PENDING',
  title: '大区「华东」新增别名「华东一区」',
  proposal: { dimension: 'area', value: '华东', alias: '华东一区' },
  evidence: '华东一区就是华东',
  people: 1,
  times: 1,
  proposedBy: 'bob',
  caliber: null,
  check: null,
  reviewedBy: null,
  reviewNote: null,
}

describe('settlement cards', () => {
  it('treat every added word alike and name where it comes from', () => {
    expect(isAlias({ ...card, type: 'METRIC_SYNONYM' })).toBe(true)
    expect(isAlias({ ...card, type: 'CALIBER_EXCLUDE' })).toBe(false)
    expect(settlementStatus('REVOKED')).toBe('已撤销')
    expect(sourceOf(card)).toBe('华东一区就是华东')
    const corrected = { ...card.proposal, source: '已验证问句「上周流水额」' }
    expect(sourceOf({ ...card, evidence: null, proposal: corrected })).toBe(corrected.source)
    expect(sourceOf({ ...card, evidence: null })).toBe('原会话已删除')
  })

  it('ask for a check first, then a reason when something needs a look', () => {
    expect(aliasStep(card)).toBe('check')
    expect(aliasStep({ ...card, check: report })).toBe('ready')
    expect(aliasStep({ ...card, check: { ...report, warnings: ['x'] } })).toBe('explain')
    expect(aliasStep({ ...card, check: { ...report, blockers: ['x'], warnings: ['y'] } })).toBe(
      'blocked',
    )
  })

  it('sum a check up in one line', () => {
    expect(checkSummary(report)).toBe('对比 12 道已知问题，没有发现问题')
    expect(checkSummary({ ...report, fixed: 2, warnings: ['x'] })).toBe(
      '对比 12 道已知问题，2 道改对，1 项需要核对',
    )
    expect(checkSummary({ ...report, blockers: ['x'] })).toBe('不能生效')
  })

  it('say how often it was mentioned and where it stands', () => {
    expect(mentioned(card)).toBe('')
    expect(mentioned({ ...card, people: 2, times: 3 })).toBe('2 人在 3 个会话中提到')
    expect(settlementStatus('VERIFYING')).toBe('指标评审中')
  })
})
