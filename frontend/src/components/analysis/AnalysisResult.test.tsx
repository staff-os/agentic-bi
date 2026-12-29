import { getInstanceByDom, type ECElementEvent } from 'echarts/core'
import { act } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createRoot } from 'react-dom/client'
import { expect, it, vi } from 'vitest'
import { blankLayout, type PickAction } from '../../lib/analysis'
import type { QueryResult } from '../../lib/types'
import { AnalysisResult } from './AnalysisResult'

it('按地区拆分金额和数量，点击任一指标仍按原地区值筛选', () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(800)
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(280)
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  const host = document.createElement('div')
  const root = createRoot(host)
  const layout = {
    ...blankLayout(),
    metrics: ['amount', 'qty'],
    time: { grain: 'day' },
    rows: ['area'],
  }
  const result: QueryResult = {
    status: 'ok',
    columns: [
      { name: 'period', role: 'time', label: '日期' },
      { name: 'area', role: 'dimension', label: '地区' },
      { name: 'amount', role: 'metric', label: '金额' },
      { name: 'qty', role: 'metric', label: '数量' },
    ],
    rows: [
      { period: '01', area: '东', amount: 25, qty: 2 },
      { period: '01', area: '西 · 北', amount: 80, qty: 5 },
      { period: '02', area: '东', amount: 0, qty: null },
    ],
    rowCount: 3,
    truncated: false,
    resultId: 'r',
    warnings: [],
    lineage: { datasets: [], calibers: [], unverified: false },
  }
  const onPick = vi.fn<(action: PickAction) => void>()
  function render(metrics: string[]) {
    act(() =>
      root.render(
        <AnalysisResult
          fields={{ metrics: [], dimensions: [], datasets: [], grains: ['day'] }}
          layout={{ ...layout, metrics }}
          result={result}
          onPick={onPick}
          onChart={vi.fn()}
        />,
      ),
    )
    const el = host.querySelector<HTMLElement>('.chart')
    const chart = el && getInstanceByDom(el)
    if (!chart) throw new Error('没有生成图表')
    const series = chart.getOption().series as { name: string; data: unknown[] }[]
    return { chart, series }
  }
  try {
    expect(render(['amount']).series.map((s) => s.name)).toEqual(['东', '西 · 北'])
    const { chart, series } = render(layout.metrics)
    expect(series).toHaveLength(4)
    expect(Object.fromEntries(series.map((s) => [s.name, s.data]))).toEqual({
      '东 · 金额': [25, 0],
      '东 · 数量': [2, null],
      '西 · 北 · 金额': [80, null],
      '西 · 北 · 数量': [5, null],
    })
    expect([...host.querySelectorAll('.pick-list button')].map((b) => b.textContent)).toEqual([
      '东',
      '西 · 北',
    ])
    const seriesName = '西 · 北 · 数量'
    const seriesIndex = series.findIndex((s) => s.name === seriesName)
    act(() => {
      chart.trigger('click', { seriesName, seriesIndex } as ECElementEvent)
    })
    act(() => host.querySelector<HTMLButtonElement>('.pick-menu button')?.click())
    expect(onPick.mock.calls[0]?.[0].apply(layout).filters).toEqual([
      { dimension: 'area', op: 'in', values: ['西 · 北'] },
    ])
    const duplicate = { ...result, rows: result.rows.map((row) => ({ ...row, area: '******' })) }
    act(() =>
      root.render(
        <AnalysisResult
          fields={{ metrics: [], dimensions: [], datasets: [], grains: ['day'] }}
          layout={layout}
          result={duplicate}
          onPick={onPick}
          onChart={vi.fn()}
        />,
      ),
    )
    expect(host.querySelector('.chart')).toBeNull()
    expect(host.querySelector('.pick-list')).toBeNull()
    expect(host.textContent).toContain('无法区分')
    expect(host.querySelectorAll('tbody tr')).toHaveLength(3)
  } finally {
    act(() => root.unmount())
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  }
})

it('恰好达到行数上限不显示截断提示，有更多行时只提示一次', () => {
  const layout = { ...blankLayout(), metrics: ['gmv'], chart: 'table' as const, limit: 10 }
  const result: QueryResult = {
    status: 'ok',
    columns: [{ name: 'gmv', role: 'metric', label: '金额' }],
    rows: Array.from({ length: 10 }, (_, gmv) => ({ gmv })),
    rowCount: 10,
    resultId: 'r',
    truncated: false,
    warnings: [],
    lineage: { datasets: [], calibers: [], unverified: false },
  }
  const render = (truncated: boolean) =>
    renderToStaticMarkup(
      <AnalysisResult
        fields={{ metrics: [], dimensions: [], datasets: [], grains: [] }}
        layout={layout}
        result={{ ...result, truncated }}
        onPick={vi.fn()}
        onChart={vi.fn()}
      />,
    )
  expect(render(false)).not.toContain('只显示前')
  expect(render(true).match(/只显示前/g)).toHaveLength(1)
})
