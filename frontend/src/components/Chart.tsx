import { useEffect, useMemo, useRef, useState } from 'react'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import { ResultRows } from './ResultTable'
import { chartRows, rankLabel } from '../lib/calculationCharts'
import { barBorderRadius, chartTokens, currentTheme } from '../lib/chartTheme'
import type { PortalTheme } from '../lib/portal'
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

/** 每个分组和指标对应一个系列。保留原始分组值供联动使用，避免从图例反推。 */
function seriesKeys(rows: QueryResult['rows'], x: string, { series, y }: ChartSpec) {
  const groups = new Map<string | null, Map<string, Record<string, unknown>>>()
  if (!series) groups.set(null, new Map())
  for (const row of rows) {
    const group = series ? String(row[series]) : null
    const category = String(row[x])
    let values = groups.get(group)
    if (!values) {
      values = new Map()
      groups.set(group, values)
    }
    // 不同原值可能显示成相同的脱敏文本，无法确定一条线应该选哪一行。
    if (values.has(category)) return null
    values.set(category, row)
  }
  return [...groups].flatMap(([group, values]) => y.map((metric) => ({ group, metric, values })))
}

/**
 * Line, bar, horizontal bar, stacked bar or pie chart for a query result. Automatically syncs its
 * palette, gridlines, and floating tooltips with the active portal theme (`light` / `dark` /
 * `blue-nssa`). With onPick, clicking a bar or slice (its category) or a line (its series) reports
 * the column and value; the same choices are offered as buttons for keyboard users.
 */
export function Chart({
  spec,
  result,
  onPick,
  picked,
  detailShown = false,
}: {
  spec: ChartSpec
  result: QueryResult
  onPick?: (column: string, value: string) => void
  picked?: string[]
  detailShown?: boolean
}) {
  const rows = useMemo(() => chartRows(spec, result), [spec, result])
  const keys = useMemo(() => {
    if (!spec.x) return []
    // 脱敏分组可能在不同日期显示成同一名称，不能据此连线或联动。
    const masked = result.lineage.maskedFields ?? []
    if (
      result.columns.some(
        (c) =>
          (c.name === spec.x || c.name === spec.series) &&
          c.role === 'dimension' &&
          masked.includes(c.label),
      )
    )
      return null
    return spec.type === 'pie' ? [] : seriesKeys(rows, spec.x, spec)
  }, [rows, spec, result])
  const ref = useRef<HTMLDivElement>(null)
  const pickRef = useRef(onPick)
  const [theme, setTheme] = useState<PortalTheme>(() => currentTheme())

  useEffect(() => {
    pickRef.current = onPick
  }, [onPick])

  useEffect(() => {
    if (typeof document === 'undefined' || typeof MutationObserver === 'undefined') return
    const sync = () => setTheme(currentTheme())
    const observer = new MutationObserver(sync)
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-theme', 'class'],
    })
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    if (!ref.current || !spec.x || !keys) return
    const x = spec.x
    const t = chartTokens(theme)
    const chart = echarts.init(ref.current, undefined, { renderer: 'svg' })
    const label = (name: string) => result.columns.find((c) => c.name === name)?.label ?? name

    const tooltipBase = {
      backgroundColor: t.tooltipBg,
      borderColor: t.tooltipBorder,
      borderWidth: 1,
      padding: [8, 12],
      textStyle: { color: t.text, fontSize: 12 },
      extraCssText: `border-radius: 10px; box-shadow: ${t.tooltipShadow}; backdrop-filter: blur(8px);`,
    }

    if (spec.type === 'pie') {
      const metric = spec.y[0] ?? ''
      chart.setOption({
        color: t.palette,
        tooltip: { ...tooltipBase, trigger: 'item' },
        legend: {
          show: true,
          type: 'scroll',
          bottom: 0,
          icon: 'roundRect',
          itemWidth: 10,
          itemHeight: 10,
          textStyle: { color: t.muted, fontSize: 12 },
        },
        series: [
          {
            type: 'pie',
            radius: ['42%', '70%'],
            center: ['50%', '45%'],
            name: label(metric),
            itemStyle: {
              borderRadius: 6,
              borderColor: t.pieBorder,
              borderWidth: 2,
            },
            label: { color: t.muted, fontSize: 12 },
            data: result.rows.map((r) => ({ name: String(r[x]), value: r[metric] as number })),
          },
        ],
      })
    } else {
      const horizontal = spec.type === 'hbar'
      const stacked = spec.type === 'stacked'
      const isLine = spec.type === 'line'
      const borderRadius = barBorderRadius(horizontal, stacked)

      const categories = [...new Set(rows.map((r) => String(r[x])))]
      const series = keys.map(({ group, metric, values }) => ({
        name:
          group === null
            ? label(metric)
            : spec.y.length === 1
              ? group
              : `${group} · ${label(metric)}`,
        type: isLine ? ('line' as const) : ('bar' as const),
        ...(stacked ? { stack: 'total' } : {}),
        ...(isLine
          ? {
              smooth: 0.25,
              symbol: 'circle',
              symbolSize: 6,
              lineStyle: spec.faint?.includes(metric)
                ? { width: 1.25, opacity: 0.55 }
                : { width: 2.5 },
            }
          : {
              barMaxWidth: 36,
              itemStyle: { borderRadius },
            }),
        data: categories.map((cat) => values.get(cat)?.[metric] ?? null),
      }))

      const categoryAxis = {
        type: 'category' as const,
        data: categories,
        axisLine: { lineStyle: { color: t.axisLine } },
        axisTick: { show: false },
        axisLabel: {
          color: t.muted,
          fontSize: 12,
          margin: 10,
          ...(spec.rank ? { formatter: (v: string) => rankLabel(spec, rows, v) } : {}),
        },
      }
      const valueAxis = {
        type: 'value' as const,
        axisLine: { show: false },
        axisTick: { show: false },
        // 横向条形图的大数值容易相互重叠。
        axisLabel: { color: t.muted, fontSize: 12, hideOverlap: true },
        splitLine: { lineStyle: { color: t.splitLine, type: 'dashed' as const } },
      }

      chart.setOption({
        color: t.palette,
        tooltip: {
          ...tooltipBase,
          trigger: 'axis',
          axisPointer: {
            type: isLine ? 'line' : 'shadow',
            lineStyle: { color: t.axisLine, type: 'dashed' },
            shadowStyle: { color: 'rgba(148, 163, 184, 0.08)' },
          },
        },
        legend: {
          show: series.length > 1,
          type: 'scroll',
          top: 0,
          icon: 'roundRect',
          itemWidth: 10,
          itemHeight: 10,
          textStyle: { color: t.muted, fontSize: 12 },
        },
        grid: {
          left: horizontal ? 96 : 56,
          right: 20,
          top: series.length > 1 ? 40 : 24,
          bottom: 28,
        },
        xAxis: horizontal ? valueAxis : categoryAxis,
        yAxis: horizontal ? { ...categoryAxis, inverse: true } : valueAxis,
        series,
      })
    }

    chart.on('click', (p) => {
      const pick = pickRef.current
      if (!pick) return
      if (spec.type !== 'line') pick(x, String(p.name))
      else if (spec.series && p.seriesIndex != null) {
        const group = keys[p.seriesIndex]?.group
        if (group != null) pick(spec.series, group)
      }
    })

    const resize = () => chart.resize()
    window.addEventListener('resize', resize)
    return () => {
      window.removeEventListener('resize', resize)
      chart.dispose()
    }
  }, [spec, result, theme, rows, keys])

  if (!spec.x || spec.type === 'kpi' || spec.type === 'table') return null
  if (!keys)
    return (
      <>
        <p className="warning" role="note">
          存在同名或脱敏分组，图表无法区分，请查看明细或调整分组。
        </p>
        {!detailShown && <ResultRows result={result} scroll />}
      </>
    )
  const pickColumn = spec.type === 'line' ? spec.series : spec.x
  const choices = pickColumn ? [...new Set(rows.map((r) => String(r[pickColumn])))] : []
  // 计算字段的列键没有含义，读屏时使用字段名称。
  const named = spec.y.map(
    (y) => result.columns.find((c) => c.name === y && c.ref?.startsWith('analysis:'))?.label ?? y,
  )
  return (
    <>
      <div
        ref={ref}
        className="chart h-[280px] w-full"
        role="img"
        aria-label={`图表：${named.join('、')}`}
      />
      {onPick && pickColumn && choices.length > 0 && (
        <div
          className="pick-list mt-2.5 flex flex-wrap gap-1.5"
          role="group"
          aria-label="点击取值联动或下钻"
        >
          {choices.map((v) => {
            const active = picked?.includes(v) ?? false
            return (
              <button
                type="button"
                key={v}
                aria-pressed={active}
                onClick={() => onPick(pickColumn, v)}
                className={`cursor-pointer rounded-full border px-2.5 py-0.5 text-xs font-medium focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                  active
                    ? 'border-accent bg-accent text-accent-foreground'
                    : 'border-border bg-surface-secondary/70 text-foreground hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground'
                }`}
              >
                {v}
              </button>
            )
          })}
        </div>
      )}
    </>
  )
}
