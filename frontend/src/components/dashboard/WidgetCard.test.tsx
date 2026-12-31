import { act, type ComponentProps } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { api } from '../../lib/api'
import type { DataView, Widget } from '../../lib/dashboard'
import type { Catalog } from '../../lib/types'
import { WidgetCard } from './WidgetCard'

const widget: Widget = {
  id: 'w',
  title: '各大区GMV',
  kind: 'table',
  linkage: true,
  followTime: true,
  layout: { w: 6, h: 'M' },
  query: {
    version: 'semq/v1',
    metrics: [{ metric: 'gmv' }],
    dimensions: [{ dimension: 'area' }],
  },
}

const dataWith = (to: string[] | null): DataView => ({
  applied: [],
  ignored: [],
  timeFollowed: false,
  options: to && { from: ['area'], to },
  result: {
    status: 'ok',
    resultId: 'r',
    truncated: false,
    rowCount: 2,
    warnings: [],
    columns: [
      { name: 'area', role: 'dimension', ref: 'dim:area', label: '大区' },
      { name: 'gmv', role: 'metric', ref: 'metric:gmv', label: 'GMV' },
    ],
    rows: [
      { area: '华东', gmv: 1 },
      { area: '华南', gmv: 2 },
    ],
    lineage: { datasets: [], calibers: [], unverified: false },
  },
})

const dimensions = [
  { key: 'area', name: '大区' },
  { key: 'province', name: '省份', parent: 'area' },
  { key: 'channel', name: '渠道' },
  { key: 'd1', name: '维度一' },
  { key: 'd2', name: '维度二' },
  { key: 'd3', name: '维度三' },
  { key: 'd4', name: '维度四' },
]
const catalog = { metrics: [], datasets: [], dimensions } as unknown as Catalog
const jump = { title: '明细', open: vi.fn() }

type Props = ComponentProps<typeof WidgetCard>
let host: HTMLElement
let root: ReturnType<typeof createRoot>
let onPick: ReturnType<typeof vi.fn<Props['onPick']>>
let onDrill: ReturnType<typeof vi.fn<NonNullable<Props['onDrill']>>>

const render = (props: Partial<Props>) =>
  act(async () => {
    root.render(
      <WidgetCard
        dashboardId="d"
        widget={widget}
        state={{ dimensions: {}, linkage: {} }}
        refresh={0}
        draft={false}
        catalog={catalog}
        onPick={onPick}
        onAsk={vi.fn()}
        onDrill={onDrill}
        {...props}
      />,
    )
    await Promise.resolve()
  })

const click = (name: string) =>
  act(() => {
    const found = [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === name)
    if (!found) throw new Error(`没有按钮「${name}」`)
    found.click()
  })

/** 操作菜单里的按钮，没有菜单时为 null。 */
const menu = () => {
  const group = host.querySelector('.drill-menu')
  return group && [...group.querySelectorAll('button')].map((b) => b.textContent?.trim())
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.spyOn(api.dashboards, 'data').mockResolvedValue(dataWith(['channel']))
  onPick = vi.fn<Props['onPick']>()
  onDrill = vi.fn<NonNullable<Props['onDrill']>>()
  host = document.createElement('div')
  document.body.append(host)
  root = createRoot(host)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('点击后维度目录才到达，已打开的菜单补上可展开的维度', async () => {
  await render({ catalog: null, jump })
  click('华东')
  expect(menu()).toEqual(['打开「明细」', '按「华东」筛选看板', '取消'])
  await render({ jump })
  expect(menu()).toEqual(['按 渠道 展开', '打开「明细」', '按「华东」筛选看板', '取消'])
  click('按 渠道 展开')
  expect(onDrill).toHaveBeenCalledWith([{ dimension: 'area', value: '华东', to: 'channel' }])
  expect(onPick).not.toHaveBeenCalled()
  expect(menu()).toBeNull()
})

it('没有跳转时点击立即联动一次，目录到达后再给出展开项', async () => {
  await render({ catalog: null })
  click('华东')
  expect(onPick).toHaveBeenCalledExactlyOnceWith('area', '华东')
  expect(menu()).toBeNull()
  await render({ state: { dimensions: {}, linkage: { area: ['华东'] } } })
  expect(menu()).toEqual(['按 渠道 展开', '关闭'])
  expect(onPick).toHaveBeenCalledTimes(1)
})

it('再次点击已选的值只取消筛选，目录到达后也不弹菜单', async () => {
  const state = { dimensions: {}, linkage: { area: ['华东'] } }
  await render({ catalog: null, state })
  click('华东')
  expect(onPick).toHaveBeenCalledExactlyOnceWith('area', '华东')
  await render({})
  expect(menu()).toBeNull()
})

it('维度较多时目录晚到，列表默认选中第一项并按它展开', async () => {
  vi.mocked(api.dashboards.data).mockResolvedValue(dataWith(['channel', 'd1', 'd2', 'd3', 'd4']))
  await render({ catalog: null, jump })
  click('华东')
  await render({ jump })
  click('按此维度展开')
  expect(onDrill).toHaveBeenCalledWith([{ dimension: 'area', value: '华东', to: 'channel' }])
})

it('重新取数时保留菜单，返回后按服务端最新的可展开维度更新', async () => {
  await render({ jump })
  click('华东')
  let done: (d: DataView) => void = () => {}
  vi.mocked(api.dashboards.data).mockReturnValue(new Promise((r) => (done = r)))
  await render({ jump, reload: 1 })
  expect(menu()).toContain('按 渠道 展开')
  await act(async () => {
    done(dataWith(null))
    await Promise.resolve()
  })
  expect(menu()).toEqual(['打开「明细」', '按「华东」筛选看板', '取消'])
})

it('有下级维度时先询问，不直接联动；编辑时只联动', async () => {
  vi.mocked(api.dashboards.data).mockResolvedValue(dataWith(['province', 'channel']))
  await render({})
  click('华东')
  expect(menu()).toEqual(['下钻到 省份', '按 渠道 展开', '按「华东」筛选看板', '取消'])
  expect(onPick).not.toHaveBeenCalled()
  click('取消')
  await render({ onDrill: undefined })
  click('华东')
  expect(onPick).toHaveBeenCalledExactlyOnceWith('area', '华东')
  expect(menu()).toBeNull()
})
