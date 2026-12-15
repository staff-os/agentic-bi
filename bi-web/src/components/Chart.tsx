import { useEffect, useRef } from 'react'
import { BarChart, LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import type { ChartSpec, QueryResult } from '../lib/types'

echarts.use([BarChart, LineChart, GridComponent, LegendComponent, TooltipComponent, SVGRenderer])

/** Line or bar chart for a query result, following the agent's chart suggestion. */
export function Chart({ spec, result }: { spec: ChartSpec; result: QueryResult }) {
  const ref = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (!ref.current || !spec.x) return
    const x = spec.x
    const chart = echarts.init(ref.current, undefined, { renderer: 'svg' })
    const label = (name: string) => result.columns.find((c) => c.name === name)?.label ?? name
    const categories = [...new Set(result.rows.map((r) => String(r[x])))]
    const seriesKeys = spec.series
      ? [...new Set(result.rows.map((r) => String(r[spec.series as string])))]
      : spec.y
    const series = seriesKeys.map((key) => ({
      name: spec.series ? key : label(key),
      type: spec.type === 'line' ? ('line' as const) : ('bar' as const),
      data: categories.map((cat) => {
        const row = result.rows.find(
          (r) => String(r[x]) === cat && (!spec.series || String(r[spec.series]) === key),
        )
        const metric = spec.series ? spec.y[0] : key
        return row && metric ? (row[metric] as number | null) : null
      }),
    }))
    chart.setOption({
      tooltip: { trigger: 'axis' },
      legend: { show: series.length > 1 },
      grid: { left: 60, right: 20, top: 30, bottom: 30 },
      xAxis: { type: 'category', data: categories },
      yAxis: { type: 'value' },
      series,
    })
    const resize = () => chart.resize()
    window.addEventListener('resize', resize)
    return () => {
      window.removeEventListener('resize', resize)
      chart.dispose()
    }
  }, [spec, result])

  if (!spec.x || spec.type === 'kpi' || spec.type === 'table') return null
  return <div ref={ref} className="chart" role="img" aria-label={`图表：${spec.y.join('、')}`} />
}
