import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import type { ModelingPlan } from '../../lib/modelingPlans'
import { PlanReview } from './PlanReview'

function render(state: ModelingPlan['state']) {
  const plan: ModelingPlan = {
    id: 't1',
    state,
    signature: 'rev',
    dataSource: 'warehouse',
    domain: 'trade',
    revision: 'v1',
    createdAt: '2026-01-02T10:00:00Z',
    message: '',
    probe: false,
    tables: ['orders', 'payments', 'stores'],
    budgetSeconds: 60,
    goals: [],
    completed: 3,
    total: 3,
    candidates: ['orders', 'payments', 'stores'].map((table, i) => ({
      key: table,
      name: table,
      table,
      role: i === 2 ? 'DIMENSION' : 'FACT',
      status: i === 2 ? 'REFERENCE' : 'READY',
      grain: '一条记录',
      timeField: 'day',
      metrics: ['销售额'],
      dimensions: ['地区'],
      relations: [],
      terms:
        i === 0
          ? [{ kind: '指标', name: '销售额', alias: 'sales amount', basis: '字段分词' }]
          : undefined,
      evidence: ['主键说明'],
      warnings: ['需核对币种'],
      goals: [],
      signature: table,
    })),
    results: [
      { key: 'orders', status: 'CREATED', message: '' },
      { key: 'payments', status: 'FAILED', message: '键检查未通过' },
    ],
  }
  const root = document.createElement('div')
  root.innerHTML = renderToStaticMarkup(
    <PlanReview
      plan={plan}
      busy={false}
      options={{ domains: [], dataSources: [], dimensions: [], metrics: [] }}
      submit={() => {}}
      onOpen={() => {}}
    />,
  )
  return root
}

describe('建模审核', () => {
  it('可查看逐项结果、证据与差异，不预选，不允许重复创建或采用维表', () => {
    const root = render('PARTIAL')
    expect(root.textContent).toContain('键检查未通过')
    expect(root.textContent).toContain('需核对币种')
    expect(root.textContent).toContain('主键说明')
    expect(root.textContent).toContain('1 个候选别名')
    expect(root.textContent).toContain('指标「销售额」可称为「sales amount」 · 字段分词')
    expect(root.textContent).toContain('打开草稿')
    expect(root.querySelectorAll('input:checked')).toHaveLength(0)
    const selectable = root.querySelectorAll('article input:not([disabled])')
    expect(selectable).toHaveLength(1)
    expect(selectable[0]?.getAttribute('aria-label')).toBe('选择 payments')
  })
  it('中断任务可恢复，失效任务需新建，均不得用未确认的候选建模', () => {
    for (const state of ['CANCELLED', 'TIMED_OUT', 'INTERRUPTED', 'FAILED', 'STALE'] as const) {
      const root = render(state)
      expect(root.querySelector('article input:not([disabled])')).toBeNull()
      expect(root.textContent?.includes('恢复任务')).toBe(state !== 'STALE')
    }
  })
})
