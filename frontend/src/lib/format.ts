import type { Column } from './types'

/** Formats a cell for display according to its column's unit and format. */
export function formatCell(value: unknown, column: Column): string {
  if (value === null || value === undefined) return '—'
  if (typeof value !== 'number') return String(value)
  if (column.role === 'compare' && column.name.endsWith('_diff')) {
    const sign = value > 0 ? '+' : ''
    // 比率的变化是百分点，客单价这类带单位的指标是差额。
    return !column.format || column.format === 'percent'
      ? `${sign}${(value * 100).toFixed(2)}pp`
      : sign + formatCell(value, { ...column, role: 'metric', name: '' })
  }
  if (column.format === 'percent' || column.unit === '%' || column.name.endsWith('_wow')) {
    return `${(value * 100).toFixed(2)}%`
  }
  if (column.name.endsWith('_diff')) {
    return `${value >= 0 ? '+' : ''}${(value * 100).toFixed(2)}pp`
  }
  if (column.format === 'currency' || column.unit === 'CNY') {
    return value >= 10_000 ? `¥${(value / 10_000).toFixed(2)}万` : `¥${value.toFixed(2)}`
  }
  return Number.isInteger(value) ? value.toLocaleString('zh-CN') : value.toFixed(2)
}

/** Label shown for a review's credibility. */
export function credibilityLabel(c: string): string {
  return c === 'HIGH' ? '高' : c === 'MEDIUM' ? '中' : '低'
}
