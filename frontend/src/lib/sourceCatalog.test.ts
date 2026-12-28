import { describe, expect, it } from 'vitest'
import type { DataSourceView, SnapshotRefreshView } from './datasource'
import { filterSources, initialSourceCatalog, sourceIssues, sourceType } from './sourceCatalog'

const base: DataSourceView = {
  key: 'west',
  name: '西部中心',
  address: 'west.example.com',
  type: 'MYSQL',
  typeLabel: 'MySQL',
  hasPassword: true,
  settings: { params: {} },
  status: 'OK',
  syncState: 'IDLE',
  builtIn: false,
  usageCount: 0,
  createdBy: 'sam',
  createdAt: '',
  updatedBy: 'sam',
  updatedAt: '',
  version: 1,
}
const refresh: SnapshotRefreshView = {
  everySeconds: 3600,
  ok: false,
  automatic: true,
  lastAt: '2026-12-27T10:00:00Z',
  failures: 1,
}
const rows: DataSourceView[] = [
  { ...base, status: 'FAILED', syncState: 'FAILED', usageCount: 4 },
  {
    ...base,
    key: 'central',
    name: '总部',
    address: 'central.example.com',
    syncState: 'FAILED',
    usageCount: 2,
  },
  { ...base, key: 'file', name: '计划', type: 'FILE', typeLabel: '文件' },
  {
    ...base,
    key: 'snapshot',
    name: '快照',
    address: 'api.example.com',
    connector: 'API',
    type: 'FILE',
    typeLabel: 'API 外部快照',
    refresh,
  },
  { ...base, key: 'new', name: '草稿库', type: 'ORACLE', status: 'UNTESTED' },
]
const initial = initialSourceCatalog
describe('数据源目录', () => {
  it('同一行可以有多种失败，全部异常只统计一次，未测试单列', () => {
    const { shown, issues } = filterSources(rows, [], { ...initial, issue: 'any' })
    expect(shown.map((r) => r.key)).toEqual(['west', 'central', 'snapshot'])
    expect(issues).toEqual({ connection: 1, sync: 2, refresh: 1, untested: 1, any: 3 })
    expect(filterSources(rows, [], { ...initial, issue: 'untested' }).shown).toEqual([rows[4]])
    expect(filterSources(rows, [], { ...initial, issue: 'connection' }).shown).toEqual([rows[0]])
    expect(filterSources(rows, [], { ...initial, issue: 'sync', status: 'OK' }).shown).toEqual([
      rows[1],
    ])
    expect(filterSources(rows, [], { ...initial, issue: 'refresh' }).shown).toEqual([rows[3]])
  })
  it('外部快照按实际连接器分组，未刷新、同步中和已恢复均不记为失败', () => {
    expect(sourceType({ ...base, type: 'FILE', connector: 'API' })).toBe('API')
    expect(filterSources(rows, [], { ...initial, type: 'FILE' }).shown).toEqual([rows[2]])
    expect(filterSources(rows, [], { ...initial, type: 'API' }).issues.any).toBe(1)
    expect(
      sourceIssues({ ...base, syncState: 'RUNNING', refresh: { ...refresh, lastAt: null } }),
    ).toEqual([])
    expect(sourceIssues({ ...base, syncState: 'OK', refresh: { ...refresh, ok: true } })).toEqual(
      [],
    )
  })
  it('名称、标识、地址大小写不敏感，数量按其他筛选条件重算', () => {
    const result = filterSources(rows, [], {
      ...initial,
      usage: 'used',
      q: ' EXAMPLE.COM ',
      issue: 'any',
    })
    expect(result.shown.map((s) => s.key)).toEqual(['west', 'central'])
    expect(result.choices.find((c) => c.type === 'MYSQL')?.count).toBe(2)
    expect(filterSources(rows, [], { ...initial, q: '西部' }).shown).toEqual([rows[0]])
    expect(filterSources(rows, [], { ...initial, q: 'CeNTRal', usage: 'unused' }).shown).toEqual([])
    expect(filterSources(rows, [], { ...initial, q: 'SnApShOt' }).shown).toEqual([rows[3]])
  })
  it('排序不改原顺序，缺少时间的排最后，0 张表与没有同步记录不同', () => {
    const a = {
      at: '2026-12-27T09:00:00Z',
      tables: 0,
      columns: 0,
      added: 0,
      removed: 0,
      changed: 0,
      truncated: false,
      millis: 1,
    }
    const list = [
      base,
      { ...base, key: 'b', lastSync: { ...a, tables: 3 } },
      { ...base, key: 'c', lastSync: { ...a, at: '2026-12-26T15:00:00Z' } },
    ]
    for (const descending of [true, false]) {
      for (const sort of ['tables', 'sync'] as const) {
        expect(
          filterSources(list, [], { ...initial, sort, descending }).shown.map((s) => s.key),
        ).toEqual(descending ? ['b', 'c', 'west'] : ['c', 'b', 'west'])
      }
    }
    expect(list.map((s) => s.key)).toEqual(['west', 'b', 'c'])
    expect(
      filterSources(rows, [], { ...initial, sort: 'usageCount', descending: true }).shown[0]?.key,
    ).toBe('west')
  })
})
