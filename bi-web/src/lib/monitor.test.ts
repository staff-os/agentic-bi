import { describe, expect, it } from 'vitest'
import type { Widget } from './dashboard'
import {
  MAX_CONDITIONS,
  addCondition,
  addRecipient,
  alertForm,
  alertFromWidget,
  alertProblem,
  alertQueryProblem,
  alertSpec,
  cadenceLabel,
  conditionLabel,
  conditionState,
  handlingChoices,
  incidentSpan,
  inFilters,
  itemState,
  messagePreview,
  newAlert,
  newSubscription,
  removeCondition,
  removeRecipient,
  setCondition,
  setWhere,
  shortTime,
  subscriptionForm,
  subscriptionProblem,
  subscriptionSpec,
  toggleDay,
  withGrain,
  type Incident,
  type InboxMessage,
  type MonitorItemView,
} from './monitor'

describe('cadence', () => {
  it('reads like the server says it', () => {
    expect(cadenceLabel({ every: 'day', time: '08:30' })).toBe('每天 08:30')
    expect(cadenceLabel({ every: 'month', day: 5, time: '07:00' })).toBe('每月 5 日 07:00')
    expect(cadenceLabel({ every: 'month', time: '07:00' })).toBe('每月 1 日 07:00')
    expect(cadenceLabel({ every: 'week', days: ['fri', 'mon'], time: '09:00' })).toBe(
      '每周一、五 09:00',
    )
    expect(cadenceLabel({ every: 'week', time: '09:00' })).toBe('每周 09:00')
  })

  it('keeps weekdays in order', () => {
    expect(toggleDay(['fri'], 'mon')).toEqual(['mon', 'fri'])
    expect(toggleDay(['mon', 'fri'], 'mon')).toEqual(['fri'])
  })

  it('shows times in the platform time zone', () => {
    expect(shortTime('2026-12-21T01:00:00Z')).toBe('12-21 09:00')
    expect(shortTime(null)).toBe('—')
  })
})

describe('subscriptions', () => {
  it('start weekly for the subscriber', () => {
    const f = newSubscription('经营周报', 'alice')
    expect(f.name).toBe('经营周报 · 每周一')
    expect(f.recipients).toEqual(['alice'])
    expect(subscriptionProblem(f)).toBeNull()
  })

  it('say what is missing', () => {
    const f = newSubscription('x', 'alice')
    expect(subscriptionProblem({ ...f, name: ' ' })).toBe('请填写名称')
    expect(subscriptionProblem({ ...f, name: 'x'.repeat(65) })).toBe('名称最多 64 个字')
    expect(subscriptionProblem({ ...f, recipients: [] })).toBe('至少添加一位收件人')
    expect(
      subscriptionProblem({ ...f, recipients: Array.from({ length: 51 }, (_, i) => `u${i}`) }),
    ).toBe('收件人最多 50 位')
    expect(subscriptionProblem({ ...f, channels: [] })).toBe('至少选择一个渠道')
    expect(subscriptionProblem({ ...f, cadence: { ...f.cadence, time: '9:00' } })).toBe(
      '时刻格式应为 HH:mm',
    )
    expect(subscriptionProblem({ ...f, cadence: { ...f.cadence, days: [] } })).toBe(
      '每周推送至少选择一天',
    )
    expect(subscriptionProblem({ ...f, cadence: { every: 'month', day: 30, time: '09:00' } })).toBe(
      '每月推送的日期只能是 1–28 日',
    )
    expect(subscriptionProblem({ ...f, allWidgets: false })).toBe('至少选择一个组件')
  })

  it('carry the dashboard filters that have values, and only the cadence fields used', () => {
    const f = { ...newSubscription('x', 'alice'), allWidgets: false, widgets: ['w1'] }
    const spec = subscriptionSpec('db1', f, {
      time: { relative: 'last_week' },
      dimensions: { channel: ['直播'], area: [] },
      linkage: { area: ['华东'] },
    })
    expect(spec).toEqual({
      type: 'subscription',
      dashboard: 'db1',
      widgets: ['w1'],
      cadence: { every: 'week', days: ['mon'], time: '09:00' },
      recipients: ['alice'],
      channels: ['inbox'],
      skipEmpty: true,
      readiness: { wait: true, maxHours: 4, onTimeout: 'send' },
      filters: { dimensions: { channel: ['直播'] }, time: { relative: 'last_week' } },
    })
    const monthly = subscriptionSpec(
      'db1',
      { ...f, cadence: { every: 'month', day: 3, days: ['mon'], time: '06:00' } },
      { dimensions: {}, linkage: {} },
    )
    expect(monthly.cadence).toEqual({ every: 'month', day: 3, time: '06:00' })
    expect(monthly.filters).toEqual({ dimensions: {} })
    const daily = subscriptionSpec('d', { ...f, cadence: { every: 'day', time: '06:00' } }, null)
    expect(daily.cadence).toEqual({ every: 'day', time: '06:00' })
    expect(daily.filters).toBeUndefined()
  })

  it('round-trip through the form', () => {
    const spec = subscriptionSpec('d', newSubscription('x', 'alice'), null)
    const f = subscriptionForm('名', { ...spec, widgets: undefined, skipEmpty: undefined })
    expect(f.allWidgets).toBe(true)
    expect(f.skipEmpty).toBe(true)
    expect(subscriptionForm('名', { ...spec, widgets: ['a'] }).allWidgets).toBe(false)
    expect(subscriptionForm('名', { ...spec, readiness: undefined }).readiness.wait).toBe(false)
    expect(subscriptionForm('名', spec).readiness.wait).toBe(true)
  })
})

describe('alerts', () => {
  const kpi: Widget = {
    id: 'w1',
    kind: 'kpi',
    title: '直播GMV',
    query: {
      version: 'semq/v1',
      metrics: [{ metric: 'gmv' }],
      dimensions: [],
      filters: {
        and: [
          { field: 'channel', op: 'in', value: ['直播'] },
          { field: 'area', op: '=', value: '华东' },
          { field: 'gmv', op: '>', value: 1 },
        ],
      },
      time: { range: { relative: 'yesterday' }, compare: ['wow'] },
    },
    layout: { w: 3, h: 'S' },
    followTime: true,
    linkage: true,
  }

  it('start from a KPI widget', () => {
    const f = alertFromWidget(kpi, 'alice')
    expect(f).toMatchObject({
      name: '直播GMV告警',
      metric: 'gmv',
      grain: 'day',
      conditions: [{ kind: 'change', compare: 'wow' }],
      where: { channel: ['直播'], area: ['华东'] },
      recipients: ['alice'],
    })
    const plain = alertFromWidget({ ...kpi, title: '', query: undefined }, 'alice')
    expect(plain).toMatchObject({
      name: '指标告警',
      metric: '',
      grain: 'week',
      conditions: [{ compare: 'wow' }],
    })
    const q = kpi.query ?? { version: 'semq/v1', metrics: [], dimensions: [] }
    const monthly = alertFromWidget(
      { ...kpi, query: { ...q, time: { range: { relative: 'last_month' }, compare: ['wow'] } } },
      'a',
    )
    expect(monthly.conditions[0]?.compare).toBe('mom')
  })

  it('reads dimension conditions only', () => {
    expect(inFilters(undefined)).toEqual({})
    expect(inFilters({ or: [{ field: 'a', op: 'in', value: ['x'] }] })).toEqual({})
    expect(inFilters({ field: 'a', op: 'in', value: ['x', 'y'] })).toEqual({ a: ['x', 'y'] })
    expect(inFilters({ field: 'a', op: 'eq', value: 'x' })).toEqual({ a: ['x'] })
    expect(inFilters({ field: 'a', op: 'ne', value: 'x' })).toEqual({})
  })

  it('keep a comparison that fits the period', () => {
    const f = newAlert('gmv', 'alice')
    expect(withGrain(f, 'day').conditions[0]?.compare).toBe('wow')
    expect(withGrain(f, 'month').conditions[0]?.compare).toBe('mom')
    expect(withGrain(setCondition(f, 0, { compare: 'yoy' }), 'month').conditions[0]?.compare).toBe(
      'yoy',
    )
  })

  it('set and clear conditions', () => {
    expect(setWhere({}, 'channel', ['直播'])).toEqual({ channel: ['直播'] })
    expect(setWhere({ channel: ['直播'], area: ['华东'] }, 'channel', [])).toEqual({
      area: ['华东'],
    })
  })

  it('say what is wrong', () => {
    const f = { ...newAlert('gmv', 'alice'), name: 'GMV' }
    expect(alertProblem(f)).toBeNull()
    expect(alertQueryProblem({ ...f, metric: '' })).toBe('请选择指标')
    expect(alertQueryProblem({ ...f, time: '25:00' })).toBe('时刻格式应为 HH:mm')
    expect(alertQueryProblem({ ...f, splitBy: 'area', where: { area: ['华东'] } })).toBe(
      '拆分的维度不能同时作为条件',
    )
    expect(alertQueryProblem(setCondition(f, 0, { percent: '0' }))).toBe(
      '变化幅度需在 0–1000% 之间',
    )
    expect(alertQueryProblem(setCondition(f, 0, { percent: '' }))).toBe('变化幅度需在 0–1000% 之间')
    expect(alertQueryProblem(setCondition(f, 0, { kind: 'threshold', value: 'abc' }))).toBe(
      '阈值需要是数字',
    )
    expect(alertQueryProblem(setCondition(f, 0, { kind: 'threshold', value: '100' }))).toBeNull()
    expect(alertProblem({ ...f, name: '' })).toBe('请填写名称')
  })

  it('build the request and read it back', () => {
    const f = setCondition({ ...newAlert('gmv', 'alice'), name: 'GMV', splitBy: 'area' }, 0, {
      percent: '5',
    })
    const spec = alertSpec(f)
    expect(spec).toEqual({
      type: 'alert',
      metric: 'gmv',
      grain: 'week',
      where: {},
      splitBy: 'area',
      condition: { kind: 'change', compare: 'wow', direction: 'down', percent: 5 },
      time: '09:00',
      recipients: ['alice'],
      channels: ['inbox'],
      readiness: { wait: true, maxHours: 4, onTimeout: 'send' },
    })
    expect(alertForm('GMV', spec)).toMatchObject({ ...f, recipients: ['alice'] })
    expect(alertForm('GMV', { ...spec, readiness: undefined }).readiness.wait).toBe(false)
    // 未启用自动分析时不写字段，已有规则的内容不变。
    expect(spec).not.toHaveProperty('analyze')
    const analyzed = alertSpec({ ...alertForm('GMV', spec), analyze: true })
    expect(analyzed.analyze).toBe(true)
    expect(alertForm('GMV', analyzed).analyze).toBe(true)
    const t = alertSpec({
      ...setCondition(f, 0, { kind: 'threshold', op: '>=', value: '1000' }),
      splitBy: '',
    })
    expect(t.condition).toEqual({ kind: 'threshold', op: '>=', value: 1000 })
    expect(t.splitBy).toBeUndefined()
    expect(alertForm('x', t)).toMatchObject({
      conditions: [{ kind: 'threshold', op: '>=', value: '1000' }],
    })
  })

  it('describe the condition', () => {
    const f = newAlert('gmv', 'a')
    expect(conditionLabel(f, 'GMV')).toBe('周环比下降超过 10%')
    expect(conditionLabel(setCondition(f, 0, { percent: '' }), 'GMV')).toBe('周环比下降超过 ?%')
    expect(
      conditionLabel(setCondition(f, 0, { kind: 'threshold', op: '<', value: '5' }), 'GMV'),
    ).toBe('GMV低于 5')
    expect(conditionLabel(setCondition(f, 0, { kind: 'threshold', value: '' }), 'GMV')).toBe(
      'GMV低于 ?',
    )
  })
})

describe('alerts with several conditions', () => {
  const one = { ...newAlert('gmv', 'alice'), name: 'GMV' }

  it('add, change and remove conditions within the limit', () => {
    const two = addCondition(one)
    expect(two.conditions.map((c) => c.kind)).toEqual(['change', 'anomaly'])
    expect(addCondition(two).conditions[2]?.kind).toBe('change')
    expect(removeCondition(two, 0).conditions.map((c) => c.kind)).toEqual(['anomaly'])
    expect(removeCondition(one, 0)).toBe(one)
    let full = one
    for (let i = 0; i < 10; i++) full = addCondition(full)
    expect(full.conditions).toHaveLength(MAX_CONDITIONS)
  })

  it('write one level of conditions and read them back', () => {
    const f = { ...addCondition(one), match: 'any' as const }
    const spec = alertSpec(f)
    expect(spec).toMatchObject({
      match: 'any',
      conditions: [
        { kind: 'change', compare: 'wow', direction: 'down', percent: 10 },
        { kind: 'anomaly', direction: 'down' },
      ],
    })
    expect(spec).not.toHaveProperty('condition')
    expect(alertForm('GMV', spec)).toMatchObject(f)
    // A lone condition is written the way it always was.
    const lone = alertSpec(removeCondition(f, 0))
    expect(lone.condition).toEqual({ kind: 'anomaly', direction: 'down' })
    expect(lone).not.toHaveProperty('match')
    expect(lone).not.toHaveProperty('conditions')
  })

  it('say how each condition of a trial did', () => {
    const c = { label: '异常下降', met: false, judged: true }
    expect(conditionState({ ...c, met: true })).toBe('已满足')
    expect(conditionState(c)).toBe('未满足')
    expect(conditionState({ ...c, judged: false })).toBe('无法判断')
  })

  it('read as a sentence and say which condition is wrong', () => {
    const f = addCondition(one)
    expect(conditionLabel(f, 'GMV')).toBe('全部满足：周环比下降超过 10%；异常下降')
    expect(conditionLabel({ ...f, match: 'any' }, 'GMV')).toMatch(/^任一满足：/)
    expect(alertQueryProblem(f)).toBeNull()
    expect(alertQueryProblem(setCondition(f, 1, { kind: 'threshold', value: '' }))).toBe(
      '条件 2：阈值需要是数字',
    )
    expect(alertQueryProblem(setCondition(f, 1, { kind: 'change' }))).toBe('告警条件不能重复')
  })
})

describe('recipients, states and messages', () => {
  it('add each recipient once', () => {
    expect(addRecipient(['a'], 'a')).toEqual(['a'])
    expect(addRecipient(['a'], 'b')).toEqual(['a', 'b'])
    expect(removeRecipient(['a', 'b'], 'a')).toEqual(['b'])
  })

  it('name the state', () => {
    const item = { enabled: true } as MonitorItemView
    expect(itemState(item)).toBe('运行中')
    expect(itemState({ ...item, enabled: false })).toBe('已暂停')
    expect(itemState({ ...item, enabled: false, pausedReason: '连续 5 次' })).toBe('已自动暂停')
  })

  it('preview a message', () => {
    const m = {
      body: {
        blocks: [
          { type: 'kpi', title: 'GMV', text: '¥1万' },
          { type: 'table', title: '各大区', columns: [], rows: [] },
          { type: 'note', title: '说明' },
        ],
        actions: [],
      },
    } as unknown as InboxMessage
    expect(messagePreview(m)).toBe('GMV：¥1万 · 各大区 · 说明')
  })
})

describe('anomalies', () => {
  const incident: Incident = {
    id: 'inc1',
    itemId: 'al1',
    rule: '日 GMV',
    subject: '华东 GMV',
    grain: 'day',
    status: 'OPEN',
    handling: 'NEW',
    started: '2026-12-08',
    latest: '2026-12-10',
    periods: 3,
    figure: '¥45.00万',
    updatedAt: '2026-12-11T01:00:00Z',
  }

  it('says how long one lasted and when it recovered', () => {
    expect(incidentSpan(incident)).toBe('12-08 起，触发 3 天')
    expect(incidentSpan({ ...incident, recovered: '2026-12-11' })).toBe(
      '12-08 起，触发 3 天，12-11 恢复',
    )
    expect(incidentSpan({ ...incident, grain: 'month', periods: 1 })).toContain('1 个月')
  })

  it('does not offer to make a handled one new again', () => {
    expect(handlingChoices('NEW')).toContain('NEW')
    expect(handlingChoices('CLOSED')).toEqual(['ACKNOWLEDGED', 'WORKING', 'CLOSED'])
  })
})
