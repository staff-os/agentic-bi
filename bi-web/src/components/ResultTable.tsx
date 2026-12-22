import { formatCell } from '../lib/format'
import type { QueryResult } from '../lib/types'
import { FreshnessNote, LateWarning } from './FreshnessNote'
import { UsageHints, UsageWarnings } from './UsageNotes'

/** Result rows with column labels, units and caliber lineage; only the lineage when rowsHidden. */
export function ResultTable({
  result,
  rowsHidden = false,
  scroll = false,
  limitNote = true,
  warned = false,
}: {
  result: QueryResult
  rowsHidden?: boolean
  /** Long results scroll inside the table instead of stretching the page. */
  scroll?: boolean
  /** Say here that rows are missing; dashboards say it themselves, with their own row limit. */
  limitNote?: boolean
  /** The usage warnings already stand above, next to the chart. */
  warned?: boolean
}) {
  return (
    <div className="result mt-2.5 flex flex-col gap-2">
      {!warned && <UsageWarnings notes={result.notes} />}
      {!rowsHidden && (
        <div
          className={`bi-table-wrap ${scroll ? 'bi-table-scroll' : ''}`}
          {...(scroll ? { role: 'group', 'aria-label': '结果明细，可滚动', tabIndex: 0 } : {})}
        >
          <table className="bi-table" aria-label="查询结果">
            <thead>
              <tr>
                {result.columns.map((c) => (
                  <th key={c.name} scope="col" title={c.caliber ?? undefined}>
                    {c.label}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {result.rows.map((row, i) => (
                <tr key={i}>
                  {result.columns.map((c) => (
                    <td key={c.name} className="bi-num">
                      {formatCell(row[c.name], c)}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="lineage m-0 flex flex-wrap items-center gap-1 text-xs text-muted">
        <span>口径：{result.lineage.calibers.join('、') || '—'}</span>
        <FreshnessNote list={result.freshness} />
        {limitNote && result.truncated && (
          <span className="bi-num">
            （仅显示前 {result.rows.length} 行，共 {result.rowCount} 行）
          </span>
        )}
      </p>
      <UsageHints notes={result.notes} />
      <LateWarning list={result.freshness} />
      {result.warnings.map((w) => (
        <p key={w} className="warning m-0" role="note">
          {w}
        </p>
      ))}
    </div>
  )
}
