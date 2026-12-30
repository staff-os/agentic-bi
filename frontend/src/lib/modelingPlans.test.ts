import { describe, expect, it } from 'vitest'
import {
  creatable,
  issue,
  modelingApi,
  planBalances,
  planStates,
  resumable,
  running,
  type Candidate,
  type ModelingPlan,
  type PlanCatalog,
  type PlanRequest,
} from './modelingPlans'
import type { ReconciliationWorkspace } from './reconciliation'

it('只显示已发布数据集本批次当前冻结修订的最近记录，不沿用旧版核对一致', () => {
  const run = {
    id: 'old',
    specId: 'check',
    state: 'MATCHED' as const,
    rev: 1,
    attempt: 1,
    details: [],
    createdAt: '2026-08-05T00:00:00Z',
  }
  const data: ReconciliationWorkspace = {
    definitions: {
      reviewer: false,
      metrics: [
        {
          key: 'sales',
          name: '实收',
          dataset: 'orders',
          datasetName: '订单',
          unit: '元',
          kind: 'DEMO',
          revision: 1,
          groups: [],
        },
      ],
      specs: [
        {
          id: 'check',
          owner: 'owner',
          state: 'FROZEN',
          rev: 2,
          current: true,
          canFreeze: false,
          definition: {
            metric: 'sales',
            period: '2026-07',
            controlDataset: 'ctrl',
            controlMetric: 'reference',
            unit: '元',
            groupKey: null,
            controlKey: null,
            scale: 2,
            rounding: 'HALF_UP',
            scopeRef: 'ALL',
            batch: 'snapshot',
          },
        },
      ],
    },
    runs: [
      run,
      { ...run, id: 'prev', rev: 2 },
      { ...run, id: 'recent', rev: 2, state: 'REVIEW_REQUIRED', createdAt: '2026-08-06T00:00:00Z' },
    ],
  }
  expect(planBalances(data, ['orders'])).toMatchObject([{ id: 'recent', state: '待复核' }])
  expect(planBalances(data, ['another'])).toEqual([])
  data.definitions.specs = data.definitions.specs.map((spec) => ({ ...spec, current: false }))
  expect(planBalances(data, ['orders'])).toEqual([])
})

const catalog: PlanCatalog = {
  revision: 'v1',
  truncated: false,
  tables: ['demo.pay', 'demo.item', 'demo.shop'],
  maxTables: 3,
  maxProbes: 2,
  domains: [{ key: 'org', name: '分部' }],
  references: [{ key: 'sale', name: '收款额', domain: 'org' }],
}
const input: PlanRequest = {
  dataSource: 'source',
  domain: 'org',
  tables: [],
  revision: 'v1',
  probe: false,
  goals: [],
  budgetSeconds: 60,
}
const candidate: Candidate = {
  table: 'demo.pay',
  key: 'pay',
  name: '收款',
  role: 'FACT',
  grain: '收款编号',
  status: 'READY',
  timeField: 'day',
  dimensions: [],
  metrics: [],
  evidence: [],
  goals: [],
  warnings: [],
  relations: [],
  signature: 'one',
}
const plan: ModelingPlan = {
  ...input,
  id: 'abc',
  signature: 'signed',
  state: 'READY',
  completed: 3,
  total: 3,
  createdAt: '2026-01-01T08:00:00Z',
  message: '',
  results: [],
  candidates: [
    candidate,
    { ...candidate, key: 'item' },
    { ...candidate, key: 'shop', status: 'REFERENCE' },
  ],
}

describe('整库建模', () => {
  it('截断目录不允许以空范围代表所有表，显式选表时遵循独立的探测上限', () => {
    expect(issue(catalog, input, true)).toBe('')
    expect(issue(catalog, input, false)).toMatch('至少选择')
    const truncated = { ...catalog, truncated: true }
    expect(issue(truncated, input, true)).toMatch('目录不完整')
    expect(issue(truncated, { ...input, probe: true, tables: ['demo.pay'] }, false)).toBe('')
    expect(issue(catalog, { ...input, probe: true }, true)).toMatch('2 张')
    expect(
      issue(
        { ...catalog, maxTables: 1 },
        { ...input, probe: true, tables: ['demo.pay', 'demo.shop'] },
        false,
      ),
    ).toMatch('1 张')
  })
  it('核对业务域、目录版本、目标、已发布引用和秒数', () => {
    for (const seconds of [0, 4, 10.5, 121])
      expect(issue(catalog, { ...input, budgetSeconds: seconds }, true)).toMatch('时间预算')
    for (const seconds of [5, 120])
      expect(issue(catalog, { ...input, budgetSeconds: seconds }, true)).toBe('')
    expect(issue(catalog, { ...input, domain: 'other' }, true)).toMatch('业务域')
    expect(issue(catalog, { ...input, revision: 'old' }, true)).toMatch('目录')
    expect(issue(catalog, { ...input, goals: ['查'.repeat(81)] }, true)).toMatch('80')
    expect(issue(catalog, { ...input, references: ['sale'] }, true)).toBe('')
    expect(issue(catalog, { ...input, references: ['other'] }, true)).toMatch('引用')
  })
  it('未完成、过期、空签名及已创建项不可重复采用，失败项能重试', () => {
    expect(creatable(plan).map((c) => c.key)).toEqual(['pay', 'item'])
    expect(creatable({ ...plan, signature: '' })).toEqual([])
    for (const state of Object.keys(planStates) as ModelingPlan['state'][]) {
      if (state !== 'READY' && state !== 'PARTIAL')
        expect(creatable({ ...plan, state })).toEqual([])
      expect(running(state)).toBe(['QUEUED', 'RUNNING', 'APPLYING'].includes(state))
      expect(resumable(state)).toBe(
        ['FAILED', 'TIMED_OUT', 'CANCELLED', 'INTERRUPTED'].includes(state),
      )
    }
    expect(
      creatable({
        ...plan,
        state: 'PARTIAL',
        results: [
          { key: 'pay', status: 'FAILED', message: '超时' },
          { key: 'item', status: 'CREATED', message: '' },
        ],
      }),
    ).toEqual([candidate])
  })
  it('接口只提交本次选择及签名，重试复用请求号，区分读取和修改', async () => {
    const sent: unknown[] = []
    const api = modelingApi(<T>(path: string, init?: RequestInit) => {
      sent.push([path, init?.method ?? 'GET', init?.body])
      return Promise.resolve(plan as T)
    })
    const signal = new AbortController().signal
    await api.catalog('demo&one', signal)
    await api.recent(signal)
    await api.get('ab/c', signal)
    await api.start(input, 'req-12345')
    await api.cancel(plan.id)
    await api.resume(plan.id)
    await api.apply(plan, ['pay'])
    const base = '/api/v1/modeling/plans'
    expect(sent).toEqual([
      ['/api/v1/modeling/catalog?dataSource=demo%26one', 'GET', undefined],
      [base, 'GET', undefined],
      [base + '/ab%2Fc', 'GET', undefined],
      [base, 'POST', JSON.stringify({ ...input, requestId: 'req-12345' })],
      [base + '/abc/cancel', 'POST', '{}'],
      [base + '/abc/resume', 'POST', '{}'],
      [base + '/abc/apply', 'POST', JSON.stringify({ keys: ['pay'], signature: 'signed' })],
    ])
  })
})
