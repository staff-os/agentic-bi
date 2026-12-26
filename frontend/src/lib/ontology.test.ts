import { describe, expect, it, vi } from 'vitest'
import {
  bindKeys,
  changeDataset,
  emptyAsset,
  ontologyApi,
  reference,
  referenced,
  type Draft,
} from './ontology'

const customer = {
  ...emptyAsset('OBJECT', 'admin'),
  id: 'customer',
  label: '客户',
  revision: 2,
  identityFields: ['org', 'number'],
}
const payment = {
  ...emptyAsset('EVENT', 'admin'),
  id: 'payment',
  label: '回款',
  revision: 5,
  identityFields: ['receipt'],
  subjects: [reference(customer)],
}
const draft: Draft = {
  author: 'admin',
  canReview: false,
  id: 'payment',
  definition: payment,
  rev: 9,
  state: 'DRAFT',
}

describe('业务对象', () => {
  it('引用只携带身份和版本，不能追随同名对象或新版本', () => {
    const ref = reference(customer)
    expect(ref).toEqual({ kind: 'OBJECT', id: 'customer', revision: 2 })
    expect(referenced([customer], ref)).toBe(customer)
    expect(
      referenced(
        [
          { ...customer, id: 'other' },
          { ...customer, revision: 3 },
        ],
        ref,
      ),
    ).toBeUndefined()
  })
  it('更换数据集清空原有字段、事件和指标绑定', () => {
    const next = changeDataset(
      {
        ...payment,
        metricRefs: ['amount'],
        occurredAt: 'paid_on',
        properties: [
          { id: 'total', field: 'amt', semanticType: 'MEASURE', unit: '元', role: '金额' },
        ],
      },
      { key: 'orders', name: '订单', domain: 'trade', grain: '每笔订单', fields: [], metrics: [] },
    )
    expect(next).toMatchObject({
      ...payment,
      dataset: 'orders',
      grain: '每笔订单',
      domain: 'trade',
      occurredAt: null,
      identityFields: [],
      subjects: [],
    })
    expect(changeDataset(next).domain).toBe('')
  })
  it('依主键顺序固定一侧或两侧，另一侧由管理人员确认', () => {
    expect(bindKeys(payment, customer, 'MANY_TO_ONE')).toEqual([
      { from: '', to: 'org' },
      { from: '', to: 'number' },
    ])
    expect(bindKeys(customer, payment, 'ONE_TO_MANY')).toEqual([
      { from: 'org', to: '' },
      { from: 'number', to: '' },
    ])
    expect(bindKeys(customer, customer, 'ONE_TO_ONE')).toEqual([
      { from: 'org', to: 'org' },
      { from: 'number', to: 'number' },
    ])
    expect(bindKeys(undefined, undefined, 'MANY_TO_ONE')).toEqual([])
  })
  it('每个动作提交并发版本，不能将内容修订当作锁版本', async () => {
    const call = vi.fn().mockResolvedValue(draft)
    const api = ontologyApi(call)
    await api.catalog()
    expect(call).toHaveBeenLastCalledWith('/api/v1/ontology/catalog')
    await api.save(customer)
    expect(call).toHaveBeenLastCalledWith('/api/v1/ontology/drafts', {
      method: 'POST',
      body: JSON.stringify({ definition: customer }),
    })
    await api.save(payment, draft)
    expect(call).toHaveBeenLastCalledWith('/api/v1/ontology/drafts/payment', {
      method: 'PUT',
      body: JSON.stringify({ definition: payment, expectedRev: 9 }),
    })
    for (const action of ['validate', 'submit', 'publish', 'approve', 'reject'] as const) {
      await api.transition(draft, action)
      const review = action === 'approve' || action === 'reject'
      expect(call).toHaveBeenLastCalledWith(
        '/api/v1/ontology/bundles/payment/' + (review ? 'review' : action),
        {
          method: 'POST',
          body: JSON.stringify({
            expectedRev: 9,
            approved: review ? action === 'approve' : undefined,
          }),
        },
      )
    }
  })
})
