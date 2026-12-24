import { describe, expect, it } from 'vitest'
import {
  formToWidget,
  initialState,
  widgetToForm,
  type DashboardSpec,
  type DataView,
  type SemanticQuery,
  type Widget,
} from './dashboard'
import { arrivalAt, contextOf, targetNote } from './dashboardJump'
import { decodeView } from './dashboardView'
import type { Catalog } from './types'

const catalog = {
  dimensions: [
    { key: 'area', name: '大区' },
    { key: 'channel', name: '渠道' },
    { key: 'province', name: '省份' },
  ],
} as unknown as Catalog

const widget = (query: Partial<SemanticQuery> = {}): Widget => ({
  id: 'w1',
  kind: 'bar',
  title: '各渠道GMV',
  query: {
    version: 'semq/v1',
    metrics: [{ metric: 'gmv' }],
    dimensions: [{ dimension: 'channel' }],
    time: { range: { relative: 'last_month' } },
    ...query,
  },
  layout: { w: 6, h: 'M' },
  followTime: true,
  linkage: true,
  jump: { dashboard: 'db_b' },
})

const spec = (w: Widget): DashboardSpec => ({
  title: '总览',
  description: '',
  filters: {
    time: { default: { relative: 'last_week' } },
    dimensions: [{ dimension: 'area', default: ['华东'] }],
  },
  widgets: [w],
})

const data = (patch: Partial<DataView> = {}): DataView =>
  ({ result: {}, applied: ['area'], ignored: [], timeFollowed: true, ...patch }) as DataView

const context = (w: Widget, d: DataView, picked = { dimension: 'channel', value: '直播' }) =>
  contextOf(w, spec(w), initialState(spec(w)), d, picked)

describe('what a jump takes along', () => {
  it('takes the filters behind the numbers and the clicked value', () => {
    expect(context(widget(), data())).toEqual({
      time: { relative: 'last_week' },
      values: { area: ['华东'], channel: ['直播'] },
      extra: [],
    })
    // 组件不跟随看板时间、不受筛选影响时，以组件自己的为准。
    const own = context(widget(), data({ timeFollowed: false, applied: [] }))
    expect(own).toMatchObject({ time: { relative: 'last_month' }, values: { channel: ['直播'] } })
  })

  it('takes the drill-down path and linkage, but not linkage on its own dimension', () => {
    const w = widget()
    const state = {
      ...initialState(spec(w)),
      linkage: { channel: ['搜索'], area: ['华南'] },
    }
    const d = data({
      applied: ['area'],
      drill: { path: [{ dimension: 'channel', value: '直播', to: 'province' }], at: 'province' },
    })
    expect(
      contextOf(w, spec(w), state, d, { dimension: 'province', value: '上海' }).values,
    ).toEqual({ area: ['华南'], channel: ['直播'], province: ['上海'] })
    expect(contextOf(w, spec(w), state, data({ applied: [] }), null).values).toEqual({})
  })

  it('takes simple conditions and names the ones it cannot take', () => {
    const areas = widget({ filters: { field: 'area', op: 'in', value: ['华东', '华北'] } })
    expect(context(areas, data()).values.area).toEqual(['华东'])
    const not = widget({ filters: { field: 'area', op: 'not_in', value: ['华东'] } })
    expect(context(not, data({ applied: [] }))).toMatchObject({
      values: { channel: ['直播'] },
      extra: ['组件自身的筛选条件'],
    })
    const having = widget({ having: { field: 'gmv', op: '>', value: 1 } })
    expect(context(having, data()).extra).toEqual(['组件的指标条件'])
  })
})

describe('where a jump arrives', () => {
  const target = { title: '渠道明细', time: true, dimensions: ['channel', 'area'] }

  it('sets the target filters, including those equal to neither default', () => {
    const w = widget()
    const a = arrivalAt('db_b', target, '总览', context(w, data()), catalog)
    expect(a.notice).toEqual({
      ok: true,
      text: '从「总览」跳转，已带入时间「上周」、大区「华东」、渠道「直播」。',
    })
    const there: DashboardSpec = {
      ...spec(w),
      filters: {
        time: { default: { relative: 'last_month' } },
        dimensions: [
          { dimension: 'channel', default: [] },
          { dimension: 'area', default: ['华南'] },
        ],
      },
    }
    const { state, dropped } = decodeView(a.view, there, initialState(there))
    expect(dropped).toBe(false)
    expect(state.time).toEqual({ relative: 'last_week' })
    expect(state.dimensions).toEqual({ channel: ['直播'], area: ['华东'] })
  })

  it('says what the target has no filter for', () => {
    const bare = { title: '库存', time: false, dimensions: ['area'] }
    const a = arrivalAt('db_c', bare, '总览', context(widget(), data()), catalog)
    expect(a.notice.ok).toBe(false)
    expect(a.notice.text).toContain('已带入大区「华东」')
    expect(a.notice.text).toContain('未带入时间「上周」、渠道「直播」')
  })
})

describe('choosing a target', () => {
  const name = (k: string) => catalog.dimensions.find((d) => d.key === k)?.name ?? k

  it('warns about missing filters and private targets', () => {
    const w = { dimensions: ['channel'], hasTime: true }
    const full = { time: true, dimensions: ['channel'], everyone: true }
    expect(targetNote(w, full, name)).toBeNull()
    expect(targetNote(w, { ...full, time: false, dimensions: [] }, name)).toContain(
      '没有「时间」「渠道」筛选器',
    )
    expect(targetNote(w, { ...full, everyone: false }, name)).toContain('其他人看不到跳转入口')
  })

  it('keeps the target when a widget is edited', () => {
    expect(formToWidget(widgetToForm(widget()), 'w1').jump).toEqual({ dashboard: 'db_b' })
    const without = { ...widgetToForm(widget()), jump: '' }
    expect(formToWidget(without, 'w1').jump).toBeUndefined()
    const calculated = {
      ...widget(),
      kind: 'table' as const,
      calculations: [{ label: '占比', metric: 'gmv', op: 'share', by: [] }],
    }
    expect(formToWidget(widgetToForm(calculated), 'w1').jump).toEqual({ dashboard: 'db_b' })
  })
})
