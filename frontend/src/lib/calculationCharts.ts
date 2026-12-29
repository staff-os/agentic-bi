import type { Calculation } from './analysis'
import type { ChartSpec, QueryResult } from './types'

/**
 * Drawing calculated fields: running totals and moving averages as lines, rankings as horizontal
 * bars in rank order. The server applies the same rules to dashboard widgets (WidgetCalculations).
 */

/** Bars drawn for a ranking; the rest stays in the detail table and in downloads. */
export const MAX_RANKED = 20

const isLineField = (c: Calculation) => c.op === 'running' || c.op === 'moving'

/** Running totals and moving averages that follow a line: one partition per line drawn. */
export function lineFields(calculations: Calculation[], series: string | null): Calculation[] {
  return calculations.filter(
    (c) => isLineField(c) && (series ? c.by.length === 1 && c.by[0] === series : c.by.length === 0),
  )
}

/** The ranking over all rows, which orders the bars. */
export function rankField(calculations: Calculation[]): Calculation | undefined {
  return calculations.find((c) => c.op === 'rank' && c.by.length === 0)
}

/** The result column of a calculated field; absent when the server left the field out. */
function columnOf(c: Calculation, result: QueryResult): string | null {
  return (
    result.columns.find((x) => x.ref === `analysis:${c.op}` && x.label === c.label)?.name ?? null
  )
}

const quoted = (list: Calculation[]) => list.map((c) => `「${c.label}」`).join('')

function lineView(
  spec: ChartSpec,
  result: QueryResult,
  calculations: Calculation[],
  timeOrdered: boolean,
): { spec: ChartSpec; note: string | null } {
  const all = calculations.filter((c) => isLineField(c) && columnOf(c, result))
  if (all.length === 0) return { spec, note: null }
  if (!timeOrdered)
    return { spec, note: `${quoted(all)}没有画在图上：累计和移动平均的折线需要按时间升序排列` }
  const fit = lineFields(all, spec.series)
  if (fit.length === 0) {
    const why = spec.series
      ? '折线已按维度拆分，计算字段的分组需要正好是这个维度'
      : '折线没有拆分，计算字段不能设置分组'
    return { spec, note: `${quoted(all)}没有画在图上：${why}` }
  }
  // 累计值远大于单期数值，画在一起会把其他线压平，因此有累计时只画累计。
  const running = fit.filter((c) => c.op === 'running')
  const drawn = (running.length ? running : fit).slice(0, spec.series ? 1 : undefined)
  const fields = drawn.flatMap((c) => columnOf(c, result) ?? [])
  const metrics = running.length || spec.series ? [] : [...new Set(drawn.map((c) => c.metric))]
  const rest = all.filter((c) => !drawn.includes(c))
  const omitted = [spec.series && spec.y.length > 1 ? '原指标' : '', quoted(rest)].filter(Boolean)
  return {
    spec: { ...spec, y: [...metrics, ...fields], faint: metrics },
    note: omitted.length ? `图中只画出${quoted(drawn)}，${omitted.join('和')}见明细数据` : null,
  }
}

/** The chart with the calculated fields it can show, and what was left out. */
export function withCalculations(
  spec: ChartSpec,
  result: QueryResult,
  calculations: Calculation[] | undefined,
  timeOrdered: boolean,
): { spec: ChartSpec; note: string | null } {
  if (!calculations?.length) return { spec, note: null }
  if (spec.type === 'line') return lineView(spec, result, calculations, timeOrdered)
  if (spec.type !== 'hbar' || spec.series) return { spec, note: null }
  const rank = rankField(calculations)
  const column = rank && columnOf(rank, result)
  if (!column) return { spec, note: null }
  const all = result.rows.length
  return {
    spec: { ...spec, y: [rank.metric], rank: column },
    note: all > MAX_RANKED ? `图中只显示前 ${MAX_RANKED} 名，共 ${all} 名` : null,
  }
}

/** The rows a chart draws: all of them, or the top of a ranking in rank order. */
export function chartRows(spec: ChartSpec, result: QueryResult): Record<string, unknown>[] {
  const rank = spec.rank
  if (!rank) return result.rows
  const at = (r: Record<string, unknown>) =>
    typeof r[rank] === 'number' ? r[rank] : Number.POSITIVE_INFINITY
  return [...result.rows].sort((a, b) => (at(a) === at(b) ? 0 : at(a) - at(b))).slice(0, MAX_RANKED)
}

/** 「1. 直播」: a category with its rank. */
export function rankLabel(spec: ChartSpec, rows: Record<string, unknown>[], value: string): string {
  const row = rows.find((r) => String(r[spec.x ?? '']) === value)
  const rank = spec.rank ? row?.[spec.rank] : null
  return typeof rank === 'number' ? `${rank}. ${value}` : value
}
