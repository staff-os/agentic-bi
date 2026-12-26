import { expect, it } from 'vitest'
import {
  adoptionSummary,
  countExtractedRules,
  formatFilterRule,
  formatMetricRule,
  suggestedRules,
  formatDriftSummary,
  formatFallbackSummary,
  formatNullRate,
  relationEvidence,
  suggestedChoices,
  suggestedMetricLabel,
  type Advice,
  type ExtractedSqlRules,
  type FieldValueProfile,
  type RuleDriftReport,
  type SuggestedRelation,
} from './modelAdvice'
import type { DatasetSpec, MetricSpec } from './dataset'
const safe: SuggestedRelation = {
  id: 'valid',
  table: 'dim_customer',
  role: '维表',
  keys: [],
  basis: '数据库外键',
  status: 'READY',
  reason: '',
  completed: true,
  unique: true,
  sampled: 8,
  matched: 8,
  nullRows: 0,
  elapsedMs: 12,
}
const plan: Advice = {
  signature: 's',
  kind: '明细事实表',
  grain: '订单行',
  grainBasis: '主键',
  timeField: 'dt',
  fields: [],
  metrics: [],
  warnings: [],
  relations: [safe],
}
const draft = { grain: '', timeField: null } as DatasetSpec
it('按实际口径展示建议，文件指标须逐项确认', () => {
  const count = {
    key: 'rows',
    name: '记录数',
    aggregation: { function: 'COUNT', field: 'id' },
    unit: '条',
    fileEvidence: 'snapshot',
  } as MetricSpec
  const avg = {
    key: 'duration',
    name: '平均耗时',
    aggregation: { function: 'AVG', field: 'duration' },
    unit: '',
  } as MetricSpec
  expect(suggestedMetricLabel(count)).toBe('记录数 · COUNT(id) · 条')
  expect(suggestedMetricLabel(avg)).toBe('平均耗时 · AVG(duration) · 单位待核实')
  expect(suggestedChoices({ ...plan, metrics: [count, avg] }, draft)).toEqual([
    'grain',
    'time',
    'join:valid',
  ])
})
it('不覆盖既有粒度、时间字段，不默认采用有歧义的角色', () => {
  expect(suggestedChoices(plan, draft)).toEqual(['grain', 'time', 'join:valid'])
  expect(
    suggestedChoices(
      { ...plan, relations: [safe, { ...safe, id: 'other' }] },
      { ...draft, grain: '人工粒度', timeField: 'created' },
    ),
  ).toEqual([])
})
it('未完成、低匹配、空样本、空键、重复键不得预选', () => {
  for (const change of [
    { completed: false },
    { unique: false },
    { matched: 7 },
    { matched: 0, sampled: 0 },
    { nullRows: 1 },
    { status: 'BLOCKED' as const },
  ]) {
    expect(suggestedChoices({ ...plan, relations: [{ ...safe, ...change }] }, draft)).not.toContain(
      'join:valid',
    )
  }
  expect(relationEvidence({ ...safe, sampled: 0, matched: 0 })).toContain('无主表样本')
  expect(relationEvidence({ ...safe, unique: false })).toContain('不唯一')
  expect(relationEvidence(safe)).toContain('8/8')
})

it('值域画像脱敏摘要与规则计数正确处理敏感列与兜底值', () => {
  const normal: FieldValueProfile = {
    tenant: 't1',
    dataSource: 'warehouse',
    tableName: 'fct_traffic_di',
    columnName: 'shop_level',
    dataType: 'VARCHAR',
    protectedColumn: false,
    sampledRows: 100,
    nullCount: 5,
    distinctCount: 4,
    topValues: [{ value: 'A', rows: 70 }],
    fallbackCodes: [{ value: '-1', rows: 12 }],
    profiledAt: '2026-12-24T10:00:00Z',
  }
  const secret: FieldValueProfile = {
    ...normal,
    columnName: 'visitor_phone',
    protectedColumn: true,
    fallbackCodes: [{ value: '13800001111', rows: 1 }],
  }
  expect(formatNullRate(normal)).toBe('5.0%')
  expect(formatFallbackSummary(normal)).toBe('含兜底值：-1（12.0%）')
  expect(formatFallbackSummary(secret)).toBe('敏感列已保护（仅统计计数）')

  const rules: ExtractedSqlRules = {
    sourceSqlHash: '0123456789abcdef',
    caseGroups: [
      {
        targetAlias: 'channel_group',
        branches: [
          {
            branchOrder: 1,
            conditionSql: "channel = '直播'",
            actionSql: "'内容电商'",
            branchFingerprint: 'aaa',
          },
        ],
        nodeFingerprint: 'bbb',
      },
    ],
    filters: [
      {
        tableAlias: 'f',
        columnName: 'is_test',
        operator: 'eq',
        values: ['0'],
        nodeFingerprint: 'ccc',
      },
    ],
    joins: [],
    metricFormulas: [
      {
        targetAlias: 'gmv',
        aggregation: 'SUM',
        expressionSql: 'f.gmv',
        inlineFilterFingerprints: [],
        nodeFingerprint: 'ddd',
      },
    ],
    skippedReasons: [],
  }
  expect(countExtractedRules(rules)).toBe(3)
  // 指标会带上全部条件，过滤条件默认不单独勾选。
  expect(suggestedRules(rules)).toEqual({
    cases: ['channel_group'],
    joins: [],
    metrics: ['gmv'],
    filters: [],
    filterMetrics: [],
  })
  const filter = {
    tableAlias: 'f',
    columnName: 'is_test',
    operator: 'eq',
    values: ['0'],
    nodeFingerprint: 'ccc',
  }
  expect(formatFilterRule(filter)).toBe('is_test 等于 0')
  expect(formatFilterRule({ ...filter, operator: 'is_null', values: [] })).toBe('is_test 为空')
  expect(rules.metricFormulas.map(formatMetricRule)).toEqual(['gmv: SUM(f.gmv)'])
  const none = {
    draft: {} as DatasetSpec,
    adoptedFields: [],
    adoptedJoins: [],
    adoptedMetrics: [],
    adoptedFilters: [],
    notes: [],
    sourceSqlHash: '',
  }
  expect(adoptionSummary(none)).toContain('没有变化')
  expect(adoptionSummary({ ...none, adoptedJoins: ['dim_region'], adoptedMetrics: ['gmv'] })).toBe(
    '已加入当前草稿，尚未保存：1 条关联（dim_region），1 个指标（gmv）。请核对名称和单位。',
  )

  const drift: RuleDriftReport = {
    datasetKey: 'ds_demo',
    hasDrift: true,
    currentSqlHash: 'bbbb',
    trackedRules: 1,
    driftedRules: [
      {
        kind: '计算字段',
        fieldKey: 'channel_group',
        sourceReference: 'prod_v1',
        recordedSqlHash: 'aaaa',
        currentSqlHash: 'bbbb',
        extractedAt: '2026-12-24T10:00:00Z',
      },
    ],
  }
  expect(formatDriftSummary(drift)).toContain('计算字段 channel_group')
  expect(formatDriftSummary({ ...drift, hasDrift: false, driftedRules: [] })).toBe('')
})
