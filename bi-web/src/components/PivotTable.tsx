import { useState } from 'react'
import { pivot, pivotMatrix, type Summary } from '../lib/analysis'
import { formatCell } from '../lib/format'
import type { QueryResult } from '../lib/types'

// 列多时横向滚动，键盘需要能聚焦到这里。
const SCROLLABLE = { role: 'group', 'aria-label': '交叉表内容，可滚动', tabIndex: 0 }

/** A long result spread over a column dimension, with the server's subtotals when there are any. */
export function PivotTable({
  result,
  rows,
  column,
  summaries,
  flipped: initial = false,
  onFlip,
}: {
  result: QueryResult
  /** Result columns that identify a line, coarsest first. */
  rows: string[]
  column: string
  summaries: Summary[]
  /** Whether rows and columns start out swapped. */
  flipped?: boolean
  onFlip?: (flipped: boolean) => void
}) {
  const [flipped, setFlipped] = useState(initial)
  const p = pivot(result, rows, column)
  if (p.clash) {
    return (
      <p className="warning m-0" role="note">
        脱敏后多个分组显示为相同的值，不能排成交叉表，请改用明细表查看。
      </p>
    )
  }
  const matrix = pivotMatrix(p, column, summaries, flipped)
  const label = flipped
    ? result.columns.find((c) => c.name === column)?.label
    : p.keys.map((k) => k.label).join(' / ')
  return (
    <div className="result flex flex-col gap-2">
      <div className="bi-inline-row flex-wrap">
        <button
          type="button"
          className="bi-link-btn"
          aria-pressed={flipped}
          onClick={() => {
            setFlipped(!flipped)
            onFlip?.(!flipped)
          }}
        >
          行列转置
        </button>
        {summaries.length > 0 && (
          <span className="text-xs text-muted">
            小计与合计按筛选后的完整指标口径重新计算，窗口与分析计算列不重复汇总。
          </span>
        )}
      </div>
      <div
        className={`bi-table-wrap ${matrix.lines.length > 20 ? 'bi-table-scroll' : ''}`}
        {...SCROLLABLE}
      >
        <table aria-label="交叉表" className="pivot bi-table">
          <thead>
            <tr>
              <th scope="col">{label || '指标'}</th>
              {matrix.headers.flatMap((v, i) =>
                p.metrics.map((m) => (
                  <th key={i + '-' + m.name} scope="col">
                    {v} · {m.label}
                  </th>
                )),
              )}
            </tr>
          </thead>
          <tbody>
            {matrix.lines.map((line, i) => (
              <tr key={i} className={line.total ? 'bg-surface-secondary font-semibold' : ''}>
                <th scope="row">{line.label}</th>
                {line.values.map((v, j) => {
                  const m = p.metrics[j % p.metrics.length]
                  return (
                    <td className="bi-num" key={j}>
                      {m ? formatCell(v, m) : '—'}
                    </td>
                  )
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {p.cut && <p role="note">列维度只显示前 50 列。</p>}
    </div>
  )
}
