import { describe, expect, it } from 'vitest'
import {
  dataRequest,
  stateFor,
  type DashboardSpec,
  type FilterState,
  type Widget,
} from './dashboard'
import {
  AUTO_REFRESH,
  MAX_VIEW,
  autoRefreshLabel,
  breadcrumb,
  dashboardLink,
  decodeView,
  drillDown,
  drillTargets,
  encodeView,
  exportRequest,
  fileNameOf,
  freshnessSummary,
  linkTarget,
  reloadDue,
  withDrill,
} from './dashboardView'
import type { DataFreshness } from './freshness'
import type { Catalog } from './types'

const widget = (id: string, kind: Widget['kind'], dimension?: string): Widget => ({
  id,
  kind,
  title: id,
  query: {
    version: 'semq/v1',
    metrics: [{ metric: 'gmv' }],
    dimensions: dimension ? [{ dimension }] : [],
  },
  layout: { w: 6, h: 'M' },
  followTime: true,
  linkage: true,
})

const spec: DashboardSpec = {
  title: '周报',
  description: '',
  filters: {
    time: { default: { relative: 'last_week' } },
    dimensions: [{ dimension: 'area', default: [] }],
  },
  widgets: [
    widget('w1', 'bar', 'area'),
    widget('w2', 'kpi'),
    { ...widget('t1', 'text'), query: undefined, text: '说明' },
  ],
  autoRefresh: 15,
}

const base: FilterState = {
  time: { relative: 'last_week' },
  dimensions: { area: [] },
  linkage: {},
  drill: {},
}

const catalog = {
  dimensions: [
    { key: 'area', name: '大区', synonyms: [], values: [] },
    { key: 'province', name: '省份', synonyms: [], values: [], parent: 'area' },
    { key: 'city', name: '城市', synonyms: [], values: [], parent: 'province' },
    { key: 'channel', name: '渠道', synonyms: [], values: [], parent: null },
  ],
} as unknown as Catalog

describe('automatic reload', () => {
  it('offers fixed intervals and labels them', () => {
    expect(AUTO_REFRESH.map((o) => o.minutes)).toEqual([0, 5, 15, 30, 60])
    expect(autoRefreshLabel(15)).toBe('每 15 分钟自动刷新')
    expect(autoRefreshLabel(0)).toBeNull()
    expect(autoRefreshLabel(undefined)).toBeNull()
  })

  it('is due once an interval has passed', () => {
    const last = new Date('2026-12-15T09:00:00')
    expect(reloadDue(15, last, new Date('2026-12-15T09:14:59'))).toBe(false)
    expect(reloadDue(15, last, new Date('2026-12-15T09:15:00'))).toBe(true)
    expect(reloadDue(0, last, new Date('2026-12-16T09:00:00'))).toBe(false)
    expect(reloadDue(undefined, last, new Date('2026-12-16T09:00:00'))).toBe(false)
  })
})

describe('drill-down', () => {
  it('offers finer dimensions first, then any other the server allows', () => {
    const options = { from: ['area'], to: ['province', 'channel', 'unknown'] }
    expect(drillTargets(catalog, options, 'area')).toEqual({
      finer: [{ key: 'province', name: '省份' }],
      other: [{ key: 'channel', name: '渠道' }],
    })
    // 城市不是大区的直接下级，仍可以直接展开。
    expect(drillTargets(catalog, { from: ['area'], to: ['city'] }, 'area').other).toEqual([
      { key: 'city', name: '城市' },
    ])
    const none = { finer: [], other: [] }
    expect(drillTargets(catalog, options, 'channel')).toEqual(none)
    expect(drillTargets(catalog, null, 'area')).toEqual(none)
    expect(drillTargets(null, options, 'area')).toEqual(none)
    expect(drillDown([], 'area', '华东', 'province')).toEqual([
      { dimension: 'area', value: '华东', to: 'province' },
    ])
  })

  it('sends the chosen dimension with requests, exports and links', () => {
    const path = drillDown([], 'area', '华东', 'channel')
    const state = { ...base, drill: { w1: path } }
    expect(dataRequest(state, { widget: 'w1' }).drill).toEqual(path)
    expect(exportRequest(state, false).drill).toEqual({ w1: path })
    const link = encodeView(state, spec) ?? ''
    expect(decodeView(link, spec, base).state.drill).toEqual({ w1: path })
  })

  it('keeps one path per widget and shows a breadcrumb', () => {
    const path = drillDown([], 'area', '华东', 'province')
    const drill = withDrill({ w9: path }, 'w1', path)
    expect(Object.keys(drill)).toEqual(['w9', 'w1'])
    expect(withDrill(drill, 'w1', [])).toEqual({ w9: path })
    expect(withDrill(undefined, 'w1', [])).toEqual({})
    expect(breadcrumb(catalog, [...path, { dimension: 'province', value: '浙江' }])).toEqual([
      { label: '大区：全部', depth: 0 },
      { label: '华东', depth: 1 },
      { label: '浙江', depth: 2 },
    ])
    expect(breadcrumb(null, [{ dimension: 'x', value: 'v' }])[0]?.label).toBe('x：全部')
    expect(breadcrumb(catalog, [])).toEqual([])
  })

  it('drops drill paths of widgets the stored version lacks', () => {
    const state = { ...base, drill: { w1: drillDown([], 'area', '华东', 'province'), gone: [] } }
    expect(Object.keys(stateFor(state, spec).drill ?? {})).toEqual(['w1'])
  })
})

describe('data through', () => {
  const f = (dataset: string, latest: string | null, status = 'FRESH'): DataFreshness => ({
    dataset,
    name: dataset === 'ds_trade' ? '交易' : '库存',
    latest,
    status,
    note: status === 'LATE' ? `${dataset}延迟` : null,
  })

  it('takes the earliest date and lists late datasets once', () => {
    const s = freshnessSummary([
      [f('ds_trade', '2026-12-14')],
      [f('ds_inventory', '2026-12-13', 'LATE'), f('ds_trade', '2026-12-14')],
      [],
    ])
    expect(s?.through).toBe('12-13')
    expect(s?.late.map((x) => x.dataset)).toEqual(['ds_inventory'])
    expect(s?.detail).toBe('交易：2026-12-14\n库存：2026-12-13')
  })

  it('is empty without datasets and tolerates unknown dates', () => {
    expect(freshnessSummary([[], []])).toBeNull()
    expect(freshnessSummary([[f('ds_trade', null, 'UNKNOWN')]])).toEqual({
      through: null,
      late: [],
      detail: '交易：未知',
    })
  })
})

describe('links', () => {
  it('leaves the default view out of the link', () => {
    expect(encodeView(base, spec)).toBe('')
    expect(dashboardLink('/app', 'db_1', '')).toBe('/app?dashboard=db_1')
  })

  it('round-trips filters, linkage and drill-downs', () => {
    const state: FilterState = {
      time: { relative: 'last_n_days', n: 7 },
      dimensions: { area: ['华东'] },
      linkage: { area: ['华南'] },
      drill: { w1: drillDown([], 'area', '华东', 'province') },
    }
    const view = encodeView(state, spec)
    expect(view).toMatch(/^[A-Za-z0-9_-]+$/)
    const link = dashboardLink('https://bi.example.com/', 'db_1', view ?? '')
    const target = linkTarget(new URL(link).search)
    expect(target?.dashboard).toBe('db_1')
    const back = decodeView(target?.view ?? '', spec, base)
    expect(back.dropped).toBe(false)
    expect(back.state).toEqual({
      time: { relative: 'last_n_days', n: 7 },
      dimensions: { area: ['华东'] },
      linkage: { area: ['华南'] },
      drill: { w1: [{ dimension: 'area', value: '华东', to: 'province' }] },
    })
  })

  it('drops what no longer fits the dashboard', () => {
    const enc = (v: unknown) =>
      btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(v))))
        .replace(/\+/g, '-')
        .replace(/\//g, '_')
        .replace(/=+$/, '')
    const stale = decodeView(
      enc({
        t: { relative: 'yesterday', bogus: 1 },
        d: { area: ['华北'], channel: ['直播'] },
        l: { channel: ['直播'], area: 'x' },
        x: { w2: [], gone: [{ dimension: 'area', value: '华东' }], w1: [{ dimension: 1 }] },
        z: 1,
      }),
      spec,
      base,
    )
    expect(stale.dropped).toBe(true)
    expect(stale.state).toEqual({
      time: { relative: 'last_week' },
      dimensions: { area: ['华北'] },
      linkage: {},
      drill: {},
    })
    expect(decodeView('%%%', spec, base)).toEqual({ state: base, dropped: true })
    expect(decodeView(enc([1]), spec, base).dropped).toBe(true)
    expect(decodeView(enc({ d: 1, l: 2, x: 3 }), spec, base).dropped).toBe(true)
    const noTime = { ...spec, filters: { dimensions: spec.filters.dimensions } }
    expect(decodeView(enc({ t: { relative: 'yesterday' } }), noTime, base).dropped).toBe(true)
    expect(linkTarget('?view=abc')).toBeNull()
    expect(linkTarget('?dashboard=db_9')).toEqual({ dashboard: 'db_9', view: null })
  })

  it('refuses views too long for a link', () => {
    const many = Array.from({ length: 800 }, (_, i) => `取值${i}`)
    expect(encodeView({ ...base, dimensions: { area: many } }, spec)).toBeNull()
    expect(MAX_VIEW).toBe(4000)
  })
})

describe('export', () => {
  it('sends filters and every non-empty drill path', () => {
    const state: FilterState = {
      ...base,
      linkage: { area: ['华东'] },
      drill: { w1: drillDown([], 'area', '华东', 'province'), w2: [] },
    }
    expect(exportRequest(state, false)).toEqual({
      time: { relative: 'last_week' },
      dimensions: { area: [] },
      linkage: { area: ['华东'] },
      drill: { w1: [{ dimension: 'area', value: '华东', to: 'province' }] },
    })
    expect(exportRequest({ dimensions: {}, linkage: {} }, true)).toEqual({
      dimensions: {},
      linkage: {},
      draft: true,
    })
  })

  it('reads the file name from the response header', () => {
    expect(
      fileNameOf(
        'attachment; filename="=?UTF-8?Q?x?="; filename*=UTF-8\'\'%E5%91%A8%E6%8A%A5_1.xlsx',
        'f.xlsx',
      ),
    ).toBe('周报_1.xlsx')
    expect(fileNameOf('attachment; filename="report.xlsx"', 'f.xlsx')).toBe('report.xlsx')
    expect(fileNameOf("attachment; filename*=UTF-8''%E0%A4%A", 'f.xlsx')).toBe('f.xlsx')
    expect(fileNameOf('attachment', 'f.xlsx')).toBe('f.xlsx')
    expect(fileNameOf(null, 'f.xlsx')).toBe('f.xlsx')
  })
})
