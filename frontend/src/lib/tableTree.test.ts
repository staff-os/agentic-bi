import { describe, expect, it } from 'vitest'
import type { TableSummary } from './datasource'
import {
  buildTableTree,
  classifyTableLayer,
  compareTablesForBase,
  initialExpandedGroups,
  matchesTableQuery,
  splitHighlight,
  tableKey,
} from './tableTree'

function tbl(name: string, extra: Partial<Omit<TableSummary, 'name'>> = {}): TableSummary {
  return {
    schema: 'public',
    name,
    type: 'TABLE',
    remarks: null,
    columnCount: 5,
    ...extra,
  }
}

describe('tableTree helpers', () => {
  it('classifies common warehouse table prefixes', () => {
    expect(classifyTableLayer('fct_traffic_di')).toBe('fact')
    expect(classifyTableLayer('dwd_order_detail')).toBe('fact')
    expect(classifyTableLayer('dws_sales_day')).toBe('fact')
    expect(classifyTableLayer('ads_kpi_summary')).toBe('fact')
    expect(classifyTableLayer('dim_region')).toBe('dim')
    expect(classifyTableLayer('ods_payment_log')).toBe('ods')
    expect(classifyTableLayer('orders')).toBe('other')
  })

  it('sorts fact tables before ods, other and dim tables', () => {
    const list = [
      tbl('dim_region'),
      tbl('orders'),
      tbl('ods_click'),
      tbl('fct_traffic_di'),
      tbl('fct_inventory_di'),
    ]
    expect(
      list
        .slice()
        .sort(compareTablesForBase)
        .map((t) => t.name),
    ).toEqual(['fct_inventory_di', 'fct_traffic_di', 'ods_click', 'orders', 'dim_region'])
  })

  it('matches queries case-insensitively across name, schema, qualified name, and remarks', () => {
    const t = tbl('fct_traffic_di', { schema: 'analytics', remarks: '流量渠道日汇总事实表' })
    expect(matchesTableQuery(t, '')).toBe(true)
    expect(matchesTableQuery(t, 'TRAFFIC')).toBe(true)
    expect(matchesTableQuery(t, 'ANALYTICS')).toBe(true)
    expect(matchesTableQuery(t, 'analytics.fct_')).toBe(true)
    expect(matchesTableQuery(t, '渠道日汇总')).toBe(true)
    expect(matchesTableQuery(t, '不存在')).toBe(false)
  })

  it('auto-groups single-schema warehouse tables by layer with fact tables first', () => {
    const tables = [
      tbl('dim_channel_group'),
      tbl('dim_region'),
      tbl('fct_inventory_di'),
      tbl('fct_trade_di'),
      tbl('fct_traffic_di'),
    ]
    const result = buildTableTree(tables, { query: '', typeFilter: 'ALL', groupMode: 'auto' })
    expect(result.mode).toBe('layer')
    expect(result.canSwitchMode).toBe(false)
    expect(result.hasViews).toBe(false)
    expect(result.totalCount).toBe(5)
    expect(result.matchedCount).toBe(5)
    expect(result.groups.map((g) => [g.label, g.tables.map((t) => t.name)])).toEqual([
      ['事实表', ['fct_inventory_di', 'fct_trade_di', 'fct_traffic_di']],
      ['维度表', ['dim_channel_group', 'dim_region']],
    ])

    const dimFirst = buildTableTree(tables, {
      query: '',
      typeFilter: 'ALL',
      groupMode: 'auto',
      preferLayer: 'dim',
    })
    expect(dimFirst.groups.map((g) => [g.label, g.hint])).toEqual([
      ['维度表', '推荐作为维表'],
      ['事实表', '事实表'],
    ])
  })

  it('auto-groups multi-schema tables by schema and allows switching to layer mode', () => {
    const tables = [
      tbl('dim_region', { schema: 'dw_core' }),
      tbl('fct_trade_di', { schema: 'dw_core' }),
      tbl('v_daily_sales', { schema: 'mart', type: 'VIEW', remarks: '日销视图' }),
    ]
    const bySchema = buildTableTree(tables, { query: '', typeFilter: 'ALL', groupMode: 'auto' })
    expect(bySchema.mode).toBe('schema')
    expect(bySchema.canSwitchMode).toBe(true)
    expect(bySchema.hasViews).toBe(true)
    expect(bySchema.groups.map((g) => [g.label, g.tables.map((t) => t.name)])).toEqual([
      ['dw_core', ['fct_trade_di', 'dim_region']],
      ['mart', ['v_daily_sales']],
    ])

    const byLayer = buildTableTree(tables, { query: '', typeFilter: 'ALL', groupMode: 'layer' })
    expect(byLayer.mode).toBe('layer')
    expect(byLayer.groups.map((g) => g.label)).toEqual(['事实表', '其他表', '维度表'])

    const onlyViews = buildTableTree(tables, { query: '', typeFilter: 'VIEW', groupMode: 'auto' })
    expect(onlyViews.matchedCount).toBe(1)
    expect(onlyViews.groups[0]?.tables[0]?.name).toBe('v_daily_sales')
  })

  it('falls back to schema grouping when single schema has only one layer', () => {
    const orders = tbl('orders', { schema: '' })
    const tables = [orders, tbl('customers', { schema: '' })]
    const result = buildTableTree(tables, { query: '', typeFilter: 'ALL', groupMode: 'auto' })
    expect(result.mode).toBe('schema')
    expect(result.groups).toHaveLength(1)
    expect(result.groups[0]?.label).toBe('default')
    expect(tableKey(orders)).toBe('.orders')
  })

  it('splits highlight segments case-insensitively', () => {
    expect(splitHighlight('fct_traffic_di', 'TRAFFIC')).toEqual([
      { text: 'fct_', match: false },
      { text: 'traffic', match: true },
      { text: '_di', match: false },
    ])
    expect(splitHighlight('abc_abc', 'abc')).toEqual([
      { text: 'abc', match: true },
      { text: '_', match: false },
      { text: 'abc', match: true },
    ])
    expect(splitHighlight('dim_region', '')).toEqual([{ text: 'dim_region', match: false }])
  })

  it('expands all groups for small trees and focuses top + selected groups for large trees', () => {
    const small = buildTableTree([tbl('fct_a', { schema: 's1' }), tbl('fct_b', { schema: 's2' })], {
      query: '',
      typeFilter: 'ALL',
      groupMode: 'schema',
    }).groups
    expect(Array.from(initialExpandedGroups(small, ''))).toEqual(['schema:s1', 'schema:s2'])

    const large = Array.from({ length: 10 }, (_, i) =>
      tbl(`fct_${i}`, { schema: `s${String(i).padStart(2, '0')}` }),
    )
    const groups = buildTableTree(large, {
      query: '',
      typeFilter: 'ALL',
      groupMode: 'schema',
    }).groups
    expect(Array.from(initialExpandedGroups(groups, 'fct_7'))).toEqual([
      'schema:s00',
      'schema:s01',
      'schema:s07',
    ])
  })
})
