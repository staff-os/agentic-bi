import { describe, expect, it } from 'vitest'
import {
  whenLateText,
  DAILY,
  describeRule,
  freshnessLine,
  notifyCommand,
  parseRule,
  readinessLabel,
  ruleOf,
  ruleProblem,
  shortDay,
  statusTone,
  type DataFreshness,
  timingText,
} from './freshness'

const f = (over: Partial<DataFreshness>): DataFreshness => ({
  dataset: 'ds_trade',
  name: '交易',
  latest: '2026-12-14',
  status: 'FRESH',
  note: null,
  ...over,
})

describe('freshness', () => {
  it('shows the earliest date and whether any dataset is late', () => {
    expect(freshnessLine(undefined)).toBeNull()
    expect(freshnessLine([f({ latest: null, status: 'UNKNOWN' })])).toBeNull()
    expect(freshnessLine([f({}), f({ dataset: 'b', name: '库存', latest: '2026-12-13' })])).toEqual(
      {
        text: '数据截至 12-13',
        late: false,
        detail: '交易：截至 12-14\n库存：截至 12-13',
      },
    )
    expect(
      freshnessLine([
        f({ status: 'LATE', note: '交易应于 12-15 06:00 前更新至 12-14' }),
        f({ status: 'LATE', latest: null, name: '库存' }),
      ]),
    ).toEqual({
      text: '数据截至 12-14',
      late: true,
      detail: '交易应于 12-15 06:00 前更新至 12-14\n库存数据延迟',
    })
    expect(freshnessLine([f({ status: 'LATE', latest: null })])?.text).toBe('数据截至 无数据')
  })

  it('formats days, tones and rules', () => {
    expect(shortDay('2026-12-14')).toBe('12-14')
    expect(shortDay(null)).toBe('无数据')
    expect(statusTone('FRESH')).toBe('ok')
    expect(statusTone('LATE')).toBe('bad')
    expect(statusTone('UNKNOWN')).toBe('muted')
    expect(parseRule(' T+1 06:00 ')).toEqual(DAILY)
    expect(parseRule('T+1')).toBeNull()
    expect(ruleOf({ ...DAILY, lag: 2, time: '09:30' })).toBe('T+2 09:30')
    expect(ruleProblem('')).toBeNull()
    expect(ruleProblem('T+1 06:00')).toBeNull()
    expect(ruleProblem('daily')).toContain('T+N HH:MM')
    expect(ruleProblem('T+8 06:00')).toBe('最多延迟 7 天')
    expect(ruleProblem('T+1 24:00')).toContain('00:00 到 23:59')
    expect(ruleProblem('T+1 06:60')).toContain('00:00 到 23:59')
    expect(describeRule({ ...DAILY, lag: 0, time: '00:00' })).toBe('每天 00:00 后应包含今天的数据')
    expect(describeRule({ ...DAILY, lag: 1, time: '06:00' })).toBe('每天 06:00 后应包含昨天的数据')
    expect(describeRule({ ...DAILY, lag: 2, time: '06:00' })).toContain('前天')
    expect(describeRule({ ...DAILY, lag: 5, time: '06:00' })).toContain('5 天前')
  })

  it('handles rules by the hour and by partition column', () => {
    const text = 'H+2 08:00-22:00 @part_hour'
    const rule = parseRule(text)
    expect(rule).toMatchObject({ unit: 'HOUR', lag: 2, from: '08:00', column: 'part_hour' })
    expect(rule && ruleOf(rule)).toBe(text)
    expect(rule && describeRule(rule)).toBe(
      '每天 08:00-22:00 产生数据，应包含 2 小时前的数据（按分区列 part_hour 检查）',
    )
    expect(ruleOf({ ...DAILY, unit: 'HOUR' })).toBe('H+1')
    expect(ruleOf({ ...DAILY, column: 'dt' })).toBe('T+1 06:00 @dt')
    expect(ruleProblem(text)).toBeNull()
    expect(ruleProblem('H+25')).toContain('24 小时')
    expect(ruleProblem('H+1 22:00-08:00')).toContain('晚于')
  })

  it('shows the hour of the dataset that reaches least far', () => {
    const hourly = f({ dataset: 'b', name: '实时订单', latestAt: '2026-12-14T09:00:00' })
    expect(freshnessLine([f({}), hourly])).toMatchObject({
      text: '数据截至 12-14 09:00',
      detail: '交易：截至 12-14\n实时订单：截至 12-14 09:00',
    })
    expect(freshnessLine([f({ latest: '2026-12-13' }), hourly])?.text).toBe('数据截至 12-13')
  })

  it('says what a run does when its data is still late', () => {
    expect(whenLateText({ whenLate: 'SEND', waitUntil: null })).toBe('不等待，按现有数据发送')
    const waitUntil = new Date(2026, 11, 15, 11, 0).toISOString()
    expect(whenLateText({ whenLate: 'WAIT_THEN_SKIP', waitUntil })).toBe(
      '最晚等到 12-15 11:00，之后跳过本次',
    )
    expect(whenLateText({ whenLate: 'WAIT_THEN_SEND', waitUntil })).toContain('注明后发送')
  })

  it('describes readiness and the notification call', () => {
    expect(readinessLabel(undefined)).toBe('不等待数据')
    expect(readinessLabel({ wait: false, maxHours: 4, onTimeout: 'send' })).toBe('不等待数据')
    expect(readinessLabel({ wait: true, maxHours: 4, onTimeout: 'send' })).toBe(
      '等待数据就绪，最多 4 小时，超时仍发送',
    )
    expect(readinessLabel({ wait: true, maxHours: 1, onTimeout: 'skip' })).toContain('跳过本次')
    expect(notifyCommand('https://bi.example.com', 'ds_trade')).toBe(
      'curl -X POST -H "Authorization: Bearer <令牌>" https://bi.example.com/api/v1/freshness/datasets/ds_trade/updated',
    )
  })
})

describe('sync timing', () => {
  it('reads as a sentence', () => {
    const base = { enabled: true, time: '03:30', everyHours: 6, weekday: 5 }
    expect(timingText({ ...base, frequency: 'HOURLY' })).toBe('每 6 小时（从 03:30 起算）')
    expect(timingText({ ...base, frequency: 'DAILY' })).toBe('每天 03:30 ')
    expect(timingText({ ...base, frequency: 'WEEKLY' })).toBe('每周五 03:30 ')
  })
})
