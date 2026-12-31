import { describe, expect, it } from 'vitest'
import {
  atomicProblem,
  blankAtomic,
  blankComposite,
  catalogStatus,
  compositeProblem,
  domainsOf,
  filterCatalog,
  formProblem,
  fromForm,
  inferAtomicAdditivity,
  insertMetric,
  openVersion,
  percent,
  replaySummary,
  splitNote,
  rollbackTarget,
  toForm,
  toNewAtomic,
  trendResult,
  value,
  versionOf,
  weekLabel,
  type AtomicDatasetOption,
  type CaliberVersion,
  type Definition,
  type EditorField,
  type MetricDetail,
  type MetricEntry,
  type Replay,
} from './metrics'

function entry(over: Partial<MetricEntry> = {}): MetricEntry {
  return {
    key: 'gmv',
    name: 'GMV',
    synonyms: ['成交额'],
    description: '',
    domain: 'trade',
    domainName: '交易',
    type: 'atomic',
    unit: 'CNY',
    format: 'currency',
    currentCaliber: 'gmv@v2',
    definition: '',
    pending: null,
    pendingNew: false,
    ...over,
  }
}

function version(v: number, status: CaliberVersion['status']): CaliberVersion {
  return {
    caliberId: `gmv@v${v}`,
    version: v,
    status,
    definition: { filters: [], timeField: 'dt', additivity: 'ADDITIVE' },
    text: '',
    diff: [],
    reason: '',
    proposedBy: null,
    proposedAt: null,
    submittedAt: null,
    reviewedBy: null,
    reviewedAt: null,
    comment: null,
    replay: null,
    applies: '全部日期',
  }
}

function detail(versions: CaliberVersion[]): MetricDetail {
  return {
    key: 'gmv',
    name: 'GMV',
    synonyms: [],
    description: '',
    domainName: '交易',
    type: 'atomic',
    unit: 'CNY',
    format: 'currency',
    owner: 'sam',
    current: versions.find((v) => v.status === 'current') ?? null,
    lineage: { dataset: '', datasetName: '', dataSource: '', table: '', fields: [], inputs: [] },
    versions,
    uses: [],
    composites: [],
    verifiedQuestions: [],
    actions: { edit: false, review: false, rollback: false, note: null },
    editor: null,
  }
}

const FIELDS: EditorField[] = [
  {
    key: 'is_test_account',
    name: '是否测试账号',
    semanticType: 'DIMENSION',
    dataType: 'int',
    values: [],
  },
  { key: 'channel', name: '渠道', semanticType: 'DIMENSION', dataType: 'varchar', values: [] },
]

describe('catalog', () => {
  it('labels the status of each metric', () => {
    expect(catalogStatus(entry())).toBe('')
    expect(catalogStatus(entry({ pending: 'draft' }))).toBe('有草稿')
    expect(catalogStatus(entry({ pending: 'review' }))).toBe('变更待评审')
    expect(catalogStatus(entry({ pending: 'review', pendingNew: true }))).toBe('待评审（新指标）')
  })

  it('filters by text, domain and type', () => {
    const rows = [
      entry(),
      entry({ key: 'aov', name: '客单价', synonyms: [], type: 'composite' }),
      entry({
        key: 'stock_qty',
        name: '库存',
        synonyms: [],
        domain: 'supply',
        domainName: '供应链',
      }),
    ]
    expect(filterCatalog(rows, '成交', '', '').map((m) => m.key)).toEqual(['gmv'])
    expect(filterCatalog(rows, 'AOV', '', '').map((m) => m.key)).toEqual(['aov'])
    expect(filterCatalog(rows, 'aov', '', '').map((m) => m.key)).toEqual(['aov'])
    expect(filterCatalog(rows, '客单', '', '').map((m) => m.key)).toEqual(['aov'])
    expect(filterCatalog(rows, '', 'supply', '').map((m) => m.key)).toEqual(['stock_qty'])
    expect(filterCatalog(rows, '', '', 'composite').map((m) => m.key)).toEqual(['aov'])
    expect(filterCatalog(rows, ' ', '', '')).toHaveLength(3)
    expect(domainsOf(rows)).toEqual([
      { key: 'trade', name: '交易' },
      { key: 'supply', name: '供应链' },
    ])
  })
})

describe('numbers', () => {
  it('formats versions, changes, weeks and values', () => {
    expect(versionOf('gmv@v2')).toBe('v2')
    expect(versionOf('plain')).toBe('plain')
    expect(versionOf(null)).toBe('—')
    expect(percent(null)).toBe('—')
    expect(percent(-0.0069)).toBe('-0.69%')
    expect(percent(0.012)).toBe('+1.20%')
    expect(percent(0)).toBe('0.00%')
    expect(weekLabel('2026-12-07')).toBe('12-07 周')
    expect(weekLabel('华东')).toBe('华东')
    expect(value(3_120_400, 'currency', 'CNY')).toBe('¥312.04万')
    expect(value(null, 'number', '')).toBe('—')
  })

  it('summarises a test run', () => {
    const run: Replay = {
      weeks: [
        { label: '2026-11-30', before: 100, after: 99, change: -0.01 },
        { label: '2026-12-07', before: 100, after: 97, change: -0.03 },
        { label: '2026-12-14', before: 0, after: 0, change: null },
      ],
      dimension: null,
      breakdown: [],
      by: 'sam',
      at: '',
    }
    expect(replaySummary(run)).toBe('近 3 周平均 -2.00%，最大 -3.00%（12-07 周）')
    expect(
      replaySummary({ ...run, weeks: [{ label: 'w', before: null, after: 1, change: null }] }),
    ).toBe('新指标，没有可对比的旧口径')
    expect(
      replaySummary({ ...run, weeks: [{ label: 'w', before: 0, after: 1, change: null }] }),
    ).toBe('没有可对比的数据')
  })

  it('说明按维度拆分的对比省略了多少取值', () => {
    const row = { label: '渠道', before: 2, after: 1, change: -0.5 }
    const run: Replay = {
      weeks: [{ ...row, label: '2026-12-07' }],
      dimension: 'channel',
      breakdown: Array.from({ length: 20 }, (_, i) => ({ ...row, label: `渠道${i}` })),
      coverage: { total: 64, truncated: false },
      by: 'sam',
      at: '',
    }
    expect(splitNote(run)).toBe('共 64 个取值，按新旧差值从大到小列出 20 个，省略 44 个。')
    expect(splitNote({ ...run, weeks: [{ ...row, before: null }] })).toContain('按数值从大到小')
    expect(splitNote({ ...run, coverage: { total: 20, truncated: false } })).toBeNull()
    expect(splitNote({ ...run, dimension: null, breakdown: [], coverage: null })).toBeNull()

    const cut = { total: 10000, truncated: true }
    expect(splitNote({ ...run, coverage: cut })).toContain('只读到 10000 个，对比不完整')
    expect(splitNote({ ...run, coverage: cut })).toContain('按新旧差值从大到小列出 20 个')
  })

  it('提示升级前保存的拆分可能不完整', () => {
    const row = { label: '渠道', before: 2, after: 1, change: -0.5 }
    const old: Replay = {
      weeks: [row],
      dimension: 'channel',
      breakdown: Array.from({ length: 20 }, () => row),
      by: 'sam',
      at: '',
    }
    expect(splitNote(old)).toContain('保存于升级前')
    expect(splitNote({ ...old, breakdown: [row] })).toBeNull()
    const masked = { ...row, label: '渠****' }
    expect(splitNote({ ...old, breakdown: [masked] })).toContain('脱敏后同名的只保留一个')
  })

  it('draws the trend as a line', () => {
    const { spec, result } = trendResult(
      [{ label: '2026-12-07', before: null, after: 5, change: null }],
      { name: 'GMV', unit: 'CNY', format: 'currency' },
    )
    expect(spec.type).toBe('line')
    expect(result.rows).toEqual([{ week: '12-07 周', value: 5 }])
    expect(result.columns[1]?.label).toBe('GMV')
  })
})

describe('versions', () => {
  it('finds the rollback target and the open version', () => {
    const d = detail([
      version(1, 'active'),
      version(2, 'active'),
      version(3, 'current'),
      version(4, 'draft'),
    ])
    expect(rollbackTarget(d)?.version).toBe(2)
    expect(openVersion(d)?.version).toBe(4)
    expect(rollbackTarget(detail([version(1, 'retired'), version(2, 'current')]))).toBeNull()
    expect(rollbackTarget(detail([version(1, 'review')]))).toBeNull()
    expect(openVersion(detail([version(1, 'current')]))).toBeNull()
  })
})

describe('caliber form', () => {
  const plain: Definition = {
    aggregation: { fn: 'SUM', field: 'pay_amount' },
    filters: [{ field: 'is_test_account', op: 'eq', values: [0] }],
    timeField: 'dt',
    additivity: 'ADDITIVE',
  }

  it('round-trips a plain definition, sending numbers for numeric fields', () => {
    const f = toForm(plain, '原因')
    expect(f.mode).toBe('plain')
    expect(f.filters).toEqual([{ field: 'is_test_account', op: 'eq', values: '0' }])
    const withChannel = {
      ...f,
      filters: [
        ...f.filters,
        { field: 'channel', op: 'not_in', values: '直播，社群, 1' },
        { field: 'channel', op: 'is_null', values: 'x' },
        { field: '', op: 'eq', values: '' },
      ],
    }
    expect(fromForm(withChannel, FIELDS)).toEqual({
      aggregation: { fn: 'SUM', field: 'pay_amount' },
      numerator: null,
      denominator: null,
      filters: [
        { field: 'is_test_account', op: 'eq', values: [0] },
        { field: 'channel', op: 'not_in', values: ['直播', '社群', '1'] },
        { field: 'channel', op: 'is_null', values: [] },
      ],
      timeField: 'dt',
      additivity: 'ADDITIVE',
      expression: null,
      effectiveFrom: null,
    })
  })

  it('改动其他内容时保留表单没有展示的半累加窗口', () => {
    const window = { dimension: 'dt', choice: 'MAX' as const, windowGroupings: ['category'] }
    const f = toForm({ ...plain, additivity: 'SEMI_ADDITIVE', nonAdditive: window })
    expect(fromForm({ ...f, filters: [] }, FIELDS).nonAdditive).toEqual(window)
    expect(fromForm({ ...f, mode: 'ratio' }, FIELDS).nonAdditive).toEqual(window)
    expect(fromForm(toForm(plain), FIELDS)).not.toHaveProperty('nonAdditive')
  })

  it('转化指标没有自己的聚合，改生效日期时原样保留转化定义', () => {
    const conversion = {
      baseMetric: 'visits',
      conversionMetric: 'orders',
      mode: 'DIMENSION' as const,
      joinDimension: 'user',
      calc: 'RATE' as const,
      windowType: 'WINDOW' as const,
      windowValue: 7,
      windowUnit: 'day',
    }
    const f = toForm(
      { filters: [], timeField: 'dt', additivity: 'NON_ADDITIVE', conversion },
      '原因',
    )
    expect(f.mode).toBe('conversion')
    expect(formProblem(f)).toBeNull()
    expect(fromForm({ ...f, effectiveFrom: '2026-12-01' }, FIELDS)).toEqual({
      aggregation: null,
      numerator: null,
      denominator: null,
      filters: [],
      timeField: 'dt',
      additivity: 'NON_ADDITIVE',
      expression: null,
      effectiveFrom: '2026-12-01',
      conversion,
    })
    expect(fromForm(toForm(plain), FIELDS)).not.toHaveProperty('conversion')
  })

  it('handles ratios and expressions', () => {
    const ratio: Definition = {
      numerator: { fn: 'SUM', field: 'pay_user_cnt' },
      denominator: { fn: 'COUNT', field: 'visit_user_cnt' },
      filters: [],
      timeField: 'dt',
      additivity: 'NON_ADDITIVE',
    }
    const f = toForm(ratio)
    expect(f.mode).toBe('ratio')
    expect(f.denFn).toBe('COUNT')
    expect(fromForm(f, FIELDS).numerator).toEqual({ fn: 'SUM', field: 'pay_user_cnt' })
    expect(fromForm(f, FIELDS).aggregation).toBeNull()
    const e = toForm({
      ...ratio,
      numerator: null,
      denominator: null,
      expression: 'gmv / order_cnt',
    })
    expect(e.mode).toBe('expression')
    expect(fromForm({ ...e, expression: ' gmv / x ' }, FIELDS)).toEqual({
      filters: [],
      timeField: '',
      additivity: 'NON_ADDITIVE',
      expression: 'gmv / x',
      effectiveFrom: null,
    })
    expect(toForm({ filters: [], timeField: '', additivity: 'ADDITIVE' }).fn).toBe('SUM')
  })

  it('keeps the date a caliber applies from, for either kind of definition', () => {
    const dated = toForm({ ...plain, effectiveFrom: '2026-12-01' })
    expect(dated.effectiveFrom).toBe('2026-12-01')
    expect(fromForm(dated, FIELDS).effectiveFrom).toBe('2026-12-01')
    expect(fromForm({ ...dated, effectiveFrom: '' }, FIELDS).effectiveFrom).toBeNull()
    const composite = { ...dated, mode: 'expression' as const, expression: 'gmv / x' }
    expect(fromForm(composite, FIELDS).effectiveFrom).toBe('2026-12-01')
    expect(formProblem({ ...dated, effectiveFrom: '', reason: '原因' })).toBeNull()
  })

  it('says what is missing', () => {
    const f = toForm(plain, '原因')
    expect(formProblem(f)).toBeNull()
    expect(formProblem({ ...f, reason: ' ' })).toBe('请填写变更原因')
    expect(formProblem({ ...f, reason: '长'.repeat(501) })).toBe('变更原因最多 500 字')
    expect(formProblem({ ...f, field: '' })).toBe('请选择聚合字段')
    expect(formProblem({ ...f, mode: 'ratio', numField: '' })).toBe('请选择分子和分母字段')
    expect(formProblem({ ...f, timeField: '' })).toBe('请选择时间字段')
    expect(formProblem({ ...f, mode: 'expression', expression: '' })).toBe('请填写表达式')
    expect(formProblem({ ...f, mode: 'expression', expression: 'a' })).toBeNull()
  })

  it('inserts metrics into an expression', () => {
    expect(insertMetric('', 'gmv')).toBe('gmv')
    expect(insertMetric('gmv ', 'order_cnt')).toBe('gmv / order_cnt')
    expect(insertMetric('gmv *', 'order_cnt')).toBe('gmv * order_cnt')
    expect(insertMetric('(', 'gmv')).toBe('( gmv')
  })
})

describe('composite form', () => {
  it('checks a new composite metric', () => {
    const c = { ...blankComposite(), name: '客单价', key: 'aov', expression: 'gmv / order_cnt' }
    expect(compositeProblem(c, false)).toBeNull()
    expect(compositeProblem(c, true)).toBe('请填写新建原因')
    expect(compositeProblem({ ...c, reason: 'r' }, true)).toBeNull()
    expect(compositeProblem({ ...c, name: '' }, false)).toBe('请填写名称')
    expect(compositeProblem({ ...c, key: 'A' }, false)).toContain('标识')
    expect(compositeProblem({ ...c, expression: ' ' }, false)).toBe('请填写表达式')
  })
})

describe('atomic form', () => {
  const ds: AtomicDatasetOption = {
    key: 'ds_trade',
    name: '交易日汇总',
    domain: 'trade',
    domainName: '交易',
    dataSource: 'warehouse',
    baseTable: 'fct_trade_di',
    defaultTimeField: 'dt',
    fields: FIELDS,
    dimensions: [{ key: 'channel', name: '渠道' }],
  }

  it('infers additivity and validates an atomic metric form', () => {
    expect(inferAtomicAdditivity({ mode: 'plain', fn: 'SUM' })).toBe('ADDITIVE')
    expect(inferAtomicAdditivity({ mode: 'plain', fn: 'MIN' })).toBe('SEMI_ADDITIVE')
    expect(inferAtomicAdditivity({ mode: 'plain', fn: 'COUNT_DISTINCT' })).toBe('NON_ADDITIVE')
    expect(inferAtomicAdditivity({ mode: 'ratio', fn: 'SUM' })).toBe('NON_ADDITIVE')

    const base = {
      ...blankAtomic(ds),
      name: '净成交额',
      key: 'net_gmv',
      field: 'pay_amount',
      synonyms: '净GMV，有效成交额',
      filters: [{ field: 'is_test_account', op: 'eq', values: '0' }],
    }
    expect(atomicProblem(base, false)).toBeNull()
    expect(atomicProblem(base, true)).toBe('请填写新建原因')
    expect(atomicProblem({ ...base, dataset: '' }, false)).toBe('请选择来源数据集')
    expect(atomicProblem({ ...base, name: '' }, false)).toBe('请填写名称')
    expect(atomicProblem({ ...base, key: 'NetGmv' }, false)).toContain('标识')
    expect(atomicProblem({ ...base, field: '' }, false)).toBe('请选择统计字段')
    expect(atomicProblem({ ...base, mode: 'ratio', numField: 'a', denField: '' }, false)).toBe(
      '请选择分子和分母字段',
    )
    expect(atomicProblem({ ...base, timeField: '' }, false)).toBe('请选择时间字段')
    expect(atomicProblem({ ...base, reason: '长'.repeat(501) }, true)).toBe('新建原因最多 500 字')

    const req = toNewAtomic({ ...base, reason: '财务口径' }, FIELDS)
    expect(req.dataset).toBe('ds_trade')
    expect(req.synonyms).toEqual(['净GMV', '有效成交额'])
    expect(req.definition.aggregation).toEqual({ fn: 'SUM', field: 'pay_amount' })
    expect(req.definition.filters).toEqual([{ field: 'is_test_account', op: 'eq', values: [0] }])
  })
})
