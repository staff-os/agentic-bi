import { QualityNote } from './QualityNote'
import { formatCell } from '../lib/format'
import { isQuestionFile } from '../lib/questionFiles'
import { remainingWarnings, resultTime } from '../lib/queryTime'
import type { QueryResult } from '../lib/types'
import { FreshnessNote, LateWarning } from './FreshnessNote'

/** Result rows with column labels, units and caliber lineage; only the lineage when rowsHidden. */
export function ResultTable({
  result,
  rowsHidden = false,
  scroll = false,
  limitNote = true,
  timeShown = false,
}: {
  result: QueryResult
  rowsHidden?: boolean
  /** Long results scroll inside the table instead of stretching the page. */
  scroll?: boolean
  /** Say here that rows are missing; dashboards say it themselves, with their own row limit. */
  limitNote?: boolean
  timeShown?: boolean
}) {
  const file = result.lineage.datasets.some(isQuestionFile)
  const time = !timeShown && resultTime(result, file)
  return (
    <div className="result mt-2.5 flex flex-col gap-2">
      {!rowsHidden && <ResultRows result={result} scroll={scroll} />}
      <p className="lineage m-0 flex flex-wrap items-center gap-1 text-xs text-muted">
        {time && <span className="bi-num">{time} · </span>}
        <span className="wrap-anywhere">
          口径：
          {file
            ? result.lineage.metrics?.map((m) => m.name).join('、') || '文件统计'
            : result.lineage.calibers.join('、') || '—'}
        </span>
        <FreshnessNote list={result.freshness} />
        {limitNote && result.truncated && (
          <span className="bi-num">（仅显示前 {result.rows.length} 行）</span>
        )}
      </p>
      {limitNote && <QualityNote value={result.quality} />}
      <LateWarning list={result.freshness} />
      {remainingWarnings(result).map((w) => (
        <p key={w} className="warning m-0" role="note">
          {w}
        </p>
      ))}
    </div>
  )
}

/** 只渲染数据行。图表回退时由外层保留原有口径和提示。 */
export function ResultRows({ result, scroll = false }: { result: QueryResult; scroll?: boolean }) {
  return (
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
  )
}
