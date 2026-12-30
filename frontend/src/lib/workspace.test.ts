import { describe, expect, it } from 'vitest'
import type { QueryResult, SessionEvent } from './types'
import {
  answerText,
  activeBusinessCard,
  defaultView,
  confirmedPlans,
  canConfirmPlan,
  dataChoices,
  dropMention,
  filterChoices,
  greeting,
  groupTurns,
  lastPinned,
  mentionAt,
  messageDatasets,
  pin,
  planNodes,
  sourceNames,
  visibleReplies,
  unavailablePinned,
  MAX_PINNED,
  questionShortcuts,
  TURN_STATUS,
} from './workspace'

/** The item at i, failing the test when there is none. */
function nth<T>(xs: T[], i: number): T {
  const x = xs[i]
  if (x === undefined) throw new Error(`no item ${i}`)
  return x
}

let n = 0
const ev = (type: string, payload: Record<string, unknown> = {}): SessionEvent => ({
  sessionId: 's',
  seq: ++n,
  type,
  payload,
  at: `2026-12-15T10:00:${String(n).padStart(2, '0')}Z`,
})

const nodes = [
  {
    id: 'a',
    title: '定位异常',
    tool: 'q',
    status: 'TODO',
    dependsOn: [],
    summary: null,
    error: null,
  },
  {
    id: 'b',
    title: '拆解原因',
    tool: 'q',
    status: 'TODO',
    dependsOn: ['a'],
    summary: null,
    error: null,
  },
]

describe('对象查询会话', () => {
  it.each([
    ['business_clarification', 'business_choice', 'clarify'],
    ['business_preview', 'business_confirm', 'confirm'],
  ] as const)('只允许在当前范围内操作最后一张 %s', (type, awaiting, expected) => {
    const scope = [{ key: 'sales', name: '销售' }]
    const user = ev('user_message', { datasets: scope })
    const card = ev(type, { actionable: true })
    const events = [user, ev('intent', { intent: 'QUERY' }), card]
    expect(activeBusinessCard(groupTurns(events).at(-1), scope)).toBeUndefined()
    events.push(ev('turn_done', { awaiting }))
    const current = groupTurns(events).at(-1)
    expect(current?.status).toBe(expected)
    expect(current?.steps).toEqual([])
    expect(activeBusinessCard(current, scope)).toBe(card.seq)
    expect(activeBusinessCard(current, [])).toBeUndefined()
    expect(activeBusinessCard(current, [{ key: 'other', name: '销售' }])).toBeUndefined()
    card.payload.actionable = false
    expect(activeBusinessCard(current, scope)).toBeUndefined()
    events.push(ev('user_message'))
    expect(activeBusinessCard(groupTurns(events).at(-1), scope)).toBeUndefined()
  })
})
describe('turns', () => {
  it('groups each message with the replies after it and reads their state', () => {
    const events = [
      ev('settlement_proposed'),
      ev('user_message', { text: '上周GMV' }),
      ev('intent', { intent: 'QUERY' }),
      ev('answer', { text: '972 万' }),
      ev('turn_done'),
      ev('user_message', { text: '上周卖得怎么样' }),
      ev('intent'),
      ev('clarification'),
      ev('turn_done', { awaiting: 'clarification' }),
      ev('user_message', { text: '为什么' }),
      ev('intent'),
      ev('plan_proposed', { planId: 'p', nodes }),
      ev('turn_done', { awaiting: 'plan', planId: 'p' }),
      ev('user_message', { text: '出错的' }),
      ev('intent'),
      ev('error', { message: 'x' }),
      ev('turn_done'),
      ev('user_message', { text: '还在跑' }),
    ]
    const turns = groupTurns(events)
    expect(turns.map((t) => t.status)).toEqual([
      'done',
      'done',
      'clarify',
      'confirm',
      'error',
      'running',
    ])
    expect(nth(turns, 0).user).toBeNull()
    expect(nth(turns, 1).steps.map((s) => s.state)).toEqual(['done', 'done', 'done'])
    expect(nth(turns, 2).steps.map((s) => s.state)).toEqual(['done', 'done', 'todo'])
    expect(nth(turns, 3).steps.map((s) => s.label)).toEqual([
      '理解问题',
      '定位异常',
      '拆解原因',
      '审查结论',
    ])
    expect(nth(turns, 4).steps.map((s) => s.state)).toEqual(['done', 'failed', 'todo'])
    expect(nth(turns, 5).steps).toEqual([])
    expect(nth(turns, 5).at).toBe(nth(turns, 5).user?.at)
    expect(visibleReplies(nth(turns, 1)).map((e) => e.type)).toEqual(['answer'])
    expect(TURN_STATUS[nth(turns, 3).status]).toBe('等你确认')
  })

  it('仅待确认的手动计划显示确认按钮，自动周报及历史记录不重复执行', () => {
    expect(canConfirmPlan(true, 'confirm', false, nodes)).toBe(true)
    expect(canConfirmPlan(undefined, 'confirm', false, nodes)).toBe(true)
    expect(canConfirmPlan(false, 'confirm', false, nodes)).toBe(false)
    expect(canConfirmPlan(true, 'confirm', true, nodes)).toBe(false)
    expect(canConfirmPlan(true, 'running', false, nodes)).toBe(false)
    expect(canConfirmPlan(undefined, 'done', false, nodes)).toBe(false)
    expect(
      canConfirmPlan(
        true,
        'confirm',
        false,
        nodes.map((n) => ({ ...n, status: 'DONE' })),
      ),
    ).toBe(false)
    expect(canConfirmPlan(false, 'done', false, nodes)).toBe(false)
    expect(canConfirmPlan(true, 'confirm', false, [])).toBe(false)
  })

  it('停止后保留完成步骤，重新分析在独立轮次中执行', () => {
    const events = [
      ev('user_message', { text: '为什么' }),
      ev('intent'),
      ev('plan_proposed', {
        planId: 'first',
        nodes,
        adjustable: true,
        requiresConfirmation: false,
      }),
      ev('node_done', { planId: 'first', node: 'a', summary: '下降' }),
      ev('node_started', { planId: 'first', node: 'b' }),
      ev('node_abandoned', { planId: 'first', nodes: ['b'], why: '用户已停止分析' }),
      ev('turn_done', { planId: 'first', stopped: true }),
      ev('user_message', { text: '为什么', reanalysisOf: 'first' }),
      ev('intent'),
      ev('plan_proposed', { planId: 'next', nodes }),
      ev('node_started', { planId: 'next', node: 'a' }),
    ]
    const turns = groupTurns(events)
    expect(turns.map((t) => t.status)).toEqual(['stopped', 'running'])
    expect(nth(turns, 0).steps.map((s) => s.state)).toEqual(['done', 'done', 'skipped', 'skipped'])
    expect(planNodes(events).first?.map((n) => n.status)).toEqual(['DONE', 'ABANDONED'])
    expect(planNodes(events).next?.map((n) => n.status)).toEqual(['RUNNING', 'TODO'])
  })

  it('follows plan nodes as they run', () => {
    const events = [
      ev('user_message', { text: '为什么' }),
      ev('intent'),
      ev('plan_proposed', { planId: 'p', nodes }),
      ev('turn_done', { awaiting: 'plan', planId: 'p' }),
      ev('plan_confirmed', { planId: 'p' }),
      ev('node_started', { node: 'a' }),
      ev('node_done', { node: 'a', summary: '华东 -12%' }),
      ev('node_started', { node: 'b' }),
      ev('node_failed', { node: 'zz' }),
    ]
    const turn = nth(groupTurns(events), 0)
    expect(turn.status).toBe('running')
    expect(turn.steps.map((s) => s.state)).toEqual(['done', 'done', 'running', 'todo'])
    expect(nth(turn.steps, 1).summary).toBe('华东 -12%')
    expect(nth(Object.values(planNodes(events)), 0).map((x) => x.status)).toEqual([
      'DONE',
      'RUNNING',
    ])
    expect(nth(nth(Object.values(planNodes(events)), 0), 0).summary).toBe('华东 -12%')
    expect(confirmedPlans(events)).toEqual(new Set(['p']))
    expect(planNodes([ev('plan_proposed', { planId: 3 }), ev('intent', {})])).toEqual({})
    expect(confirmedPlans([ev('plan_confirmed', {})]).size).toBe(0)
    const done = groupTurns([
      ...events,
      ev('node_done', { node: 'b' }),
      ev('review'),
      ev('turn_done'),
    ])
    expect(nth(done, 0).steps.every((s) => s.state === 'done')).toBe(true)
  })

  it('同名节点不跨计划，提前终止不会保留上次结论', () => {
    const first = [
      ev('user_message'),
      ev('intent'),
      ev('plan_proposed', { planId: 'trade', nodes }),
      ev('plan_confirmed', { planId: 'trade', nodes }),
      ev('node_done', { node: 'a', summary: 'GMV -9.64%' }),
      ev('node_done', { node: 'b', summary: '直播故障' }),
      ev('turn_done', { planId: 'trade' }),
    ]
    const pending = [
      ...first,
      ev('user_message'),
      ev('intent'),
      ev('plan_proposed', { planId: 'stock', nodes }),
      ev('turn_done', { planId: 'stock', awaiting: 'plan' }),
    ]
    expect(planNodes(pending).stock).toEqual(nodes)
    const replay = [
      ...pending,
      ev('plan_confirmed', { planId: 'stock', nodes }),
      ev('node_done', { node: 'a', summary: '库存 -1.55%' }),
      ev('node_abandoned', { nodes: ['b'], why: '变化不显著' }),
      ev('turn_done', { planId: 'stock' }),
    ]
    const plans = planNodes(replay)
    expect(plans.trade?.map((n) => n.summary)).toEqual(['GMV -9.64%', '直播故障'])
    expect(plans.stock?.map((n) => n.status)).toEqual(['DONE', 'ABANDONED'])
    expect(plans.stock?.map((n) => n.summary)).toEqual(['库存 -1.55%', null])
    expect(groupTurns(replay)[1]?.steps[2]).toMatchObject({ state: 'skipped', summary: '已跳过' })
    expect(nodes[0]?.status).toBe('TODO')
  })

  it('晚到的执行事件回到原计划，重跑时清空旧结果', () => {
    const log = [
      ev('user_message'),
      ev('plan_proposed', { planId: 'p1', nodes }),
      ev('turn_done', { planId: 'p1', awaiting: 'plan' }),
      ev('user_message'),
      ev('plan_proposed', { planId: 'p2', nodes }),
      ev('turn_done', { planId: 'p2', awaiting: 'plan' }),
      ev('plan_confirmed', { planId: 'p1', nodes }),
      ev('node_done', { planId: 'p1', node: 'a', summary: '旧值' }),
      ev('plan_confirmed', { planId: 'p1', nodes }),
      ev('node_failed', { planId: 'p1', node: 'a', error: '超时' }),
      ev('node_abandoned', { planId: 'p1', nodes: ['b'], why: '上游失败' }),
      ev('answer', { planId: 'p1', text: '计划未完成' }),
      ev('turn_done', { planId: 'p1' }),
    ]
    expect(planNodes(log).p2).toEqual(nodes)
    expect(planNodes(log).p1?.[0]).toMatchObject({ status: 'FAILED', error: '超时', summary: null })
    const turns = groupTurns(log)
    expect(turns.map((t) => t.status)).toEqual(['error', 'confirm'])
    expect(turns[1]?.replies.map((e) => e.type)).toEqual(['plan_proposed', 'turn_done'])
    expect(turns[0]?.steps[1]?.summary).not.toBe('旧值')
  })

  it('忽略无法定位的旧事件及未知计划', () => {
    const log = [
      ev('plan_proposed', { planId: 'old', nodes }),
      ev('user_message'),
      ev('node_done', { node: 'a', summary: '无主' }),
      ev('node_failed', { planId: 'missing', node: 'b' }),
    ]
    expect(planNodes(log).old).toEqual(nodes)
  })

  it('口径卡不重启已完成的提问，同文重问单独保留', () => {
    const question = () => ev('user_message', { text: '有哪些合同' })
    const log = [
      question(),
      ev('intent', { intent: 'DISCOVERY' }),
      ev('dialogue'),
      ev('turn_done'),
      ev('settlement_proposed'),
      question(),
      question(),
    ]
    const turns = groupTurns(log)
    expect(turns.map((t) => t.status)).toEqual(['done', 'interrupted', 'running'])
    expect(visibleReplies(nth(turns, 0)).map((e) => e.type)).toEqual([
      'dialogue',
      'settlement_proposed',
    ])
    expect(nth(turns, 1).steps).toEqual([])
  })

  it('handles an empty log and a turn with no replies yet', () => {
    expect(groupTurns([])).toEqual([])
    const t = nth(groupTurns([ev('user_message', { text: 'x' })]), 0)
    expect(t.status).toBe('running')
    expect(t.steps).toEqual([])
  })
})

describe('pinned data', () => {
  const inventory = { key: 'ds_inventory', name: '库存日快照' }
  it('reads the datasets of a message and of the latest one', () => {
    const m = ev('user_message', { datasets: [inventory, { key: 1 }, null] })
    expect(messageDatasets(m)).toEqual([inventory])
    expect(messageDatasets(null)).toEqual([])
    expect(messageDatasets(ev('user_message', { datasets: 'x' }))).toEqual([])
    expect(lastPinned([m, ev('answer'), ev('user_message', {})])).toEqual([])
    expect(lastPinned([ev('user_message', {}), m, ev('answer')])).toEqual([inventory])
    expect(lastPinned([])).toEqual([])
  })

  it('pins up to the limit and ignores duplicates', () => {
    let list = pin([], inventory).list
    expect(pin(list, inventory)).toEqual({ list, refused: null })
    list = pin(list, { key: 'a', name: 'A' }).list
    list = pin(list, { key: 'b', name: 'B' }).list
    expect(list).toHaveLength(MAX_PINNED)
    const r = pin(list, { key: 'c', name: 'C' })
    expect(r.list).toBe(list)
    expect(r.refused).toContain('最多')
  })
})

describe('mentions', () => {
  it('finds an @ that starts a word, up to the caret', () => {
    expect(mentionAt('@库存', 3)).toEqual({ start: 0, query: '库存' })
    expect(mentionAt('看 @交易', 5)).toEqual({ start: 2, query: '交易' })
    expect(mentionAt('看 @', 3)).toEqual({ start: 2, query: '' })
    expect(mentionAt('a@b.com', 7)).toBeNull()
    expect(mentionAt('@库存 的', 5)).toBeNull()
    expect(mentionAt('没有', 2)).toBeNull()
    expect(mentionAt('@' + 'x'.repeat(21), 22)).toBeNull()
  })

  it('removes the mention text', () => {
    expect(dropMention('看 @库 GMV', 4, 2)).toEqual({ text: '看  GMV', caret: 2 })
  })

  it('零指标数据不进入可选列表，历史限定也能识别失效项', () => {
    const empty = { key: 'empty', name: '流量', domain: 'trade', metrics: [] }
    const available = { key: 'ok', name: '交易', domain: 'trade', metrics: ['GMV'] }
    expect(filterChoices([empty, available], '')).toEqual([available])
    expect(filterChoices([empty, available], '流量')).toEqual([])
    expect(unavailablePinned([empty], [available, empty])).toEqual(empty)
    expect(unavailablePinned([empty], [available])).toEqual(empty)
    expect(unavailablePinned([available], [available, empty])).toBeUndefined()
    expect(unavailablePinned([available], null)).toBeUndefined()
  })

  it('lists and filters datasets by name, key or metric', () => {
    const choices = dataChoices(
      [
        { key: 'ds_trade', name: '交易渠道日汇总', domain: 'trade' },
        { key: 'ds_inventory', name: '库存日快照', domain: 'supply' },
      ],
      [
        { name: 'GMV', datasets: ['ds_trade'] },
        { name: '期末库存', datasets: ['ds_inventory'] },
      ] as never,
    )
    expect(nth(choices, 0).metrics).toEqual(['GMV'])
    expect(filterChoices(choices, ' ').length).toBe(2)
    expect(filterChoices(choices, '库存').map((c) => c.key)).toEqual(['ds_inventory'])
    expect(filterChoices(choices, 'TRADE').map((c) => c.key)).toEqual(['ds_trade'])
    expect(filterChoices(choices, 'gmv').map((c) => c.key)).toEqual(['ds_trade'])
    expect(filterChoices(choices, '利润')).toEqual([])
  })
})

describe('text', () => {
  it('copies an answer with its table', () => {
    const result = {
      columns: [
        { name: 'area', label: '大区' },
        { name: 'gmv', label: '', format: 'currency', unit: 'CNY' },
      ],
      rows: [{ area: '华东', gmv: null }],
    } as unknown as QueryResult
    expect(answerText('合计 1 万', result)).toBe('合计 1 万\n\n大区\tgmv\n华东\t—')
    expect(answerText('只有文字', undefined)).toBe('只有文字')
    expect(answerText('空', { columns: [], rows: [] } as unknown as QueryResult)).toBe('空')
  })

  it('shows trends as a chart and the rest as a table', () => {
    const spec = (type: string, x: string | null = 'dt') => ({
      type,
      x,
      y: ['gmv'],
      series: null,
      percent: false,
    })
    expect(defaultView(spec('line'))).toBe('chart')
    expect(defaultView(spec('bar'))).toBe('table')
    expect(defaultView(spec('kpi'))).toBeNull()
    expect(defaultView(spec('table'))).toBeNull()
    expect(defaultView(spec('bar', null))).toBeNull()
    expect(defaultView(undefined)).toBeNull()
  })

  it('names sources, greets and offers shortcuts', () => {
    expect(sourceNames(['ds_trade', 'x'], new Map([['ds_trade', '交易渠道日汇总']]))).toBe(
      '交易渠道日汇总、x',
    )
    const file = 'chatfile_' + 'a'.repeat(32)
    expect(sourceNames([file], new Map())).toBe('上传文件')
    expect(sourceNames([file], new Map([[file, '运费明细.xlsx']]))).toBe('运费明细.xlsx')
    expect(greeting('alice')).toBe('你好，alice')
    expect(greeting('')).toBe('你好')
    const trade = { key: 'trade', name: '交易', metrics: ['订单数'], domain: 'trade' }
    const stock = { key: 'stock', name: '库存', metrics: ['期末库存'], domain: 'supply' }
    expect(questionShortcuts(null, [])).toEqual([])
    expect(questionShortcuts([trade], []).map((s) => s.text)).toEqual([
      '为什么上周订单数变化了',
      '近8周订单数趋势',
      '上周订单数环比',
    ])
    expect(
      questionShortcuts([trade, stock], [stock]).every((s) => s.text.includes('期末库存')),
    ).toBe(true)
    expect(questionShortcuts([{ ...trade, metrics: ['GMV'] }], [])[0]?.text).toContain('GMV')
  })
})

describe('对话分流', () => {
  it.each(['CHAT', 'HELP', 'UNKNOWN', 'DISCOVERY', 'METADATA'])(
    '%s 不显示查询步骤，保留目录事件',
    (intent) => {
      const reply = ev('dialogue', { text: '可用数据' })
      const turn = nth(
        groupTurns([ev('user_message'), ev('intent', { intent }), reply, ev('turn_done')]),
        0,
      )
      expect(turn.status).toBe('done')
      expect(turn.steps).toEqual([])
      expect(visibleReplies(turn)).toEqual([reply])
    },
  )
  it('混合意图在一个轮次显示口径与数据', () => {
    const turn = nth(
      groupTurns([
        ev('user_message'),
        ev('intent', { intent: 'METADATA', next: 'QUERY' }),
        ev('dialogue'),
        ev('answer'),
        ev('turn_done'),
      ]),
      0,
    )
    expect(turn.steps).toHaveLength(3)
    expect(visibleReplies(turn).map((e) => e.type)).toEqual(['dialogue', 'answer'])
  })
})
