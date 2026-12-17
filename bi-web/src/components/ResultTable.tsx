import { formatCell } from '../lib/format'
import type { QueryResult } from '../lib/types'
import { FreshnessNote, LateWarning } from './FreshnessNote'

/** Result rows with column labels, units and caliber lineage; only the lineage when rowsHidden. */
export function ResultTable({
  result,
  rowsHidden = false,
}: {
  result: QueryResult
  rowsHidden?: boolean
}) {
  return (
    <div className="result">
      {!rowsHidden && (
        <table aria-label="查询结果">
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
                  <td key={c.name}>{formatCell(row[c.name], c)}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <p className="lineage">
        口径：{result.lineage.calibers.join('、') || '—'}
        <FreshnessNote list={result.freshness} />
        {result.truncated && `（仅显示前 ${result.rows.length} 行，共 ${result.rowCount} 行）`}
      </p>
      <LateWarning list={result.freshness} />
      {result.warnings.map((w) => (
        <p key={w} className="warning" role="note">
          {w}
        </p>
      ))}
    </div>
  )
}
