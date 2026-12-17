import { useEffect, useRef } from 'react'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import type { ChartSpec, QueryResult } from '../lib/types'

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  LegendComponent,
  TooltipComponent,
  SVGRenderer,
])

/**
 * Line, bar, horizontal bar, stacked bar or pie chart for a query result. With onPick, clicking a
 * bar or slice (its category) or a line (its series) reports the column and value; the same
 * choices are offered as buttons for keyboard users.
 */
export function Chart({
  spec,
  result,
  onPick,
  picked,
}: {
  spec: ChartSpec
  result: QueryResult
  onPick?: (column: string, value: string) => void
  picked?: string[]
}) {
  const ref = useRef<HTMLDivElement>(null)
  const pickRef = useRef(onPick)
  useEffect(() => {
    pickRef.current = onPick
  }, [onPick])

  useEffect(() => {
    if (!ref.current || !spec.x) return
    const x = spec.x
    const chart = echarts.init(ref.current, undefined, { renderer: 'svg' })
    const label = (name: string) => result.columns.find((c) => c.name === name)?.label ?? name
    const categories = [...new Set(result.rows.map((r) => String(r[x])))]
    const seriesKeys = spec.series
      ? [...new Set(result.rows.map((r) => String(r[spec.series as string])))]
      : spec.y
    const metricOf = (key: string) => (spec.series ? spec.y[0] : key)
    if (spec.type === 'pie') {
      const metric = spec.y[0] ?? ''
      chart.setOption({
        tooltip: { trigger: 'item' },
        legend: { show: true, type: 'scroll', bottom: 0 },
        series: [
          {
            type: 'pie',
            radius: ['35%', '65%'],
            name: label(metric),
            data: result.rows.map((r) => ({ name: String(r[x]), value: r[metric] as number })),
          },
        ],
      })
    }
    const horizontal = spec.type === 'hbar'
    const series = seriesKeys.map((key) => ({
      name: spec.series ? key : label(key),
      type: spec.type === 'line' ? ('line' as const) : ('bar' as const),
      ...(spec.type === 'stacked' ? { stack: 'total' } : {}),
      data: categories.map((cat) => {
        const row = result.rows.find(
          (r) => String(r[x]) === cat && (!spec.series || String(r[spec.series]) === key),
        )
        const metric = metricOf(key)
        return row && metric ? (row[metric] as number | null) : null
      }),
    }))
    const category = { type: 'category' as const, data: categories }
    const value = { type: 'value' as const }
    if (spec.type !== 'pie') {
      chart.setOption({
        tooltip: { trigger: 'axis' },
        legend: { show: series.length > 1, type: 'scroll', top: 0 },
        grid: {
          left: horizontal ? 90 : 60,
          right: 20,
          top: series.length > 1 ? 40 : 30,
          bottom: 30,
        },
        xAxis: horizontal ? value : category,
        yAxis: horizontal ? { ...category, inverse: true } : value,
        series,
      })
    }
    chart.on('click', (p) => {
      const pick = pickRef.current
      if (!pick) return
      if (spec.type !== 'line') pick(x, String(p.name))
      else if (spec.series) pick(spec.series, String(p.seriesName))
    })
    const resize = () => chart.resize()
    window.addEventListener('resize', resize)
    return () => {
      window.removeEventListener('resize', resize)
      chart.dispose()
    }
  }, [spec, result])

  if (!spec.x || spec.type === 'kpi' || spec.type === 'table') return null
  const pickColumn = spec.type === 'line' ? spec.series : spec.x
  const choices = pickColumn ? [...new Set(result.rows.map((r) => String(r[pickColumn])))] : []
  return (
    <>
      <div ref={ref} className="chart" role="img" aria-label={`图表：${spec.y.join('、')}`} />
      {onPick && pickColumn && choices.length > 0 && (
        <div className="pick-list" role="group" aria-label="点击取值联动或下钻">
          {choices.map((v) => (
            <button
              type="button"
              key={v}
              aria-pressed={picked?.includes(v) ?? false}
              onClick={() => onPick(pickColumn, v)}
            >
              {v}
            </button>
          ))}
        </div>
      )}
    </>
  )
}
