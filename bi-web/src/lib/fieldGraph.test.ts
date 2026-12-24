import { expect, it } from 'vitest'
import { fieldGraph, tracePath } from './fieldGraph'
import type { FieldTrace, MetricTrace } from './types'

const amount: FieldTrace = {
  role: 'METRIC',
  dataset: 'trade',
  datasetName: '交易',
  fieldKey: 'net',
  fieldName: '净额',
  table: 'fact',
  column: 'p.amount-r.cost',
  calculated: true,
  metricKeys: ['net'],
  operation: '求和',
  rule: 'SUM(p.amount-r.cost)',
  inputs: [
    { parent: 'net', key: 'p', name: '收入', table: 'fact', column: 'amount', calculated: false },
    {
      parent: 'net',
      key: 'cost',
      name: '成本',
      table: 'dim',
      column: 'cost',
      calculated: false,
      joinInfo: 'JOIN dim ON p.id=r.id',
    },
  ],
}
const other = {
  ...amount,
  dataset: 'returns',
  metricKeys: ['refund'],
  fieldName: '退款',
  inputs: [],
}
function metric(key: string, inputs: string[] = []): MetricTrace {
  return {
    key,
    name: key,
    caliberId: key,
    version: 1,
    role: 'PRIMARY',
    source: 'DEFAULT',
    dataset: 'trade',
    datasetName: '交易',
    table: 'fact',
    summary: key,
    timeField: '日期',
    additivity: 'ADDITIVE',
    inputs,
  }
}
it('按数据集区分同名字段，向下经过复合指标时不折返到兄弟分支', () => {
  const graph = fieldGraph(
    [amount, other],
    [
      metric('net'),
      metric('refund'),
      metric('ratio', ['net', 'refund']),
      metric('share', ['ratio']),
    ],
    true,
  )
  const field = graph.find((n) => n.label === '成本')
  if (!field) throw new Error('缺少成本节点')
  expect(field.detail).toContain('JOIN dim')
  const path = tracePath(graph, field.id)
  expect(path.has('metric:share')).toBe(true)
  expect(path.has('metric:refund')).toBe(false)
  expect(path.has('rule:1')).toBe(false)
  expect(tracePath(graph, 'metric:ratio').has('rule:1')).toBe(true)
  expect(graph.find((n) => n.id === 'metric:share')?.level).toBe(5)
})
it('业务视图不暴露表达式、表列或关联条件，历史字段没有绑定时不推断', () => {
  const graph = fieldGraph(
    [
      { ...amount, metricKeys: undefined, operation: undefined },
      { ...other, role: 'DIMENSION', masked: true, rule: '分组' },
    ],
    [metric('net')],
    false,
  )
  expect(JSON.stringify(graph)).not.toMatch(/JOIN|fact|p\.amount|SUM/)
  expect(graph.some((n) => n.label.includes('脱敏'))).toBe(true)
  expect([...tracePath(graph, 'metric:net')]).toEqual(['metric:net'])
})
