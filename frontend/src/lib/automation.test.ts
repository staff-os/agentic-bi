import { describe, expect, it } from 'vitest'
import {
  conditionResult,
  evaluationProblem,
  readReport,
  readPractice,
  stateName,
  unmetBefore,
  type CapabilityView,
  type Condition,
} from './automation'

const condition = (over: Partial<Condition>): Condition => ({
  key: 'agreement',
  name: '影子判断与用户选择一致',
  required: '',
  current: '',
  samples: 0,
  missing: 0,
  met: false,
  ...over,
})

describe('automation admission', () => {
  it('says how many more observations a condition needs', () => {
    expect(conditionResult(condition({ missing: 12 }))).toBe('未满足，还差 12 次')
    expect(conditionResult(condition({}))).toBe('未满足')
    expect(conditionResult(condition({ met: true }))).toBe('已满足')
  })

  it('asks for an acknowledgement only when it is turned on too early', () => {
    const v: CapabilityView = {
      capability: 'DATASET_CHOICE',
      state: 'OBSERVING',
      revision: 0,
      returned: false,
      ready: false,
      conditions: [condition({}), condition({ met: true })],
    }
    expect(unmetBefore(v, 'ENABLED')).toBe(1)
    expect(unmetBefore(v, 'OFF')).toBe(0)
    expect(unmetBefore({ ...v, state: 'ENABLED' }, 'ENABLED')).toBe(0)
    expect(stateName('DATASET_CHOICE', 'OBSERVING')).toBe('影子模式')
    expect(stateName('ALERT_ANALYSIS', 'OBSERVING')).toBe('观察')
  })

  it('takes only the totals from a blind test report', () => {
    const admission = { reference: 'abc123', total: 60, failed: 1, wrong: 0 }
    const text = JSON.stringify({ admission, details: { Q001: ['正确', '正确'] } })
    expect(readReport(text)).toEqual({ kind: 'DATASET_BLIND', ...admission })
    expect(() => readReport('不是 JSON')).toThrow('report.json')
    expect(() => readReport('null')).toThrow('不能登记')
    expect(() => readReport(JSON.stringify({ admission: null }))).toThrow('演练报告不计入')
    expect(() => readReport(JSON.stringify({ admission: { ...admission, total: '60' } }))).toThrow(
      '不完整',
    )
    expect(() => readReport(JSON.stringify({ admission: { ...admission, total: 0 } }))).toThrow(
      '没有触发',
    )
  })

  it('checks figures entered by hand', () => {
    expect(evaluationProblem('回放-2026Q4', '40', '2')).toBeNull()
    expect(evaluationProblem('a b c d', '40', '2')).toContain('材料编号')
    expect(evaluationProblem('回放-2026Q4', '0', '0')).toContain('大于 0')
    expect(evaluationProblem('回放-2026Q4', '4', '5')).toContain('不超过总数')
  })
})

it('练习成绩只在本地查看，混入准入字段也拒绝登记', () => {
  const side = {
    questions: 3,
    counts: { 正确: 1, 错误执行: 1, 待复核: 1 },
    clarifications: 1,
    dataset_choice: { picked: 1 },
  }
  const report = {
    manifest: { smoke: true, count: 3 },
    vary: 'dataset-choice',
    baseline: side,
    enabled: side,
  }
  expect(readPractice(JSON.stringify(report))[1]).toEqual({
    total: 3,
    correct: 1,
    wrong: 1,
    unresolved: 1,
    clarified: 1,
    picked: 1,
  })
  expect(() =>
    readReport(
      JSON.stringify({
        ...report,
        admission: { reference: 'fake', total: 100, failed: 0, wrong: 0 },
      }),
    ),
  ).toThrow('演练')
  expect(() =>
    readPractice(JSON.stringify({ ...report, enabled: { ...side, questions: 2 } })),
  ).toThrow('完整')
})
