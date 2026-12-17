import { useMemo, useState } from 'react'
import {
  CHART_LABEL,
  CHARTS,
  PERIOD,
  chartProblem,
  chartSpec,
  effectiveChart,
  pickActions,
  pivot,
  recommend,
  withShares,
  type AnalysisLayout,
  type ChartKind,
  type FieldPanel,
  type PickAction,
} from '../../lib/analysis'
import { formatCell } from '../../lib/format'
import type { ChartSpec, QueryResult } from '../../lib/types'
import { Chart } from '../Chart'
import { FreshnessNote, LateWarning } from '../FreshnessNote'

/**
 * The result of a run: chart picker, the chart (or indicator cards), a menu for a clicked value,
 * the detail or pivot table and the lineage line.
 */
export function AnalysisResult({
  fields,
  layout,
  result,
  onChart,
  onPick,
}: {
  fields: FieldPanel
  /** The layout the result was computed for, with the chart currently chosen. */
  layout: AnalysisLayout
  result: QueryResult
  onChart: (kind: ChartKind) => void
  onPick: (action: PickAction) => void
}) {
  const [menu, setMenu] = useState<{ dimension: string; value: string } | null>(null)
  const [view, setView] = useState<'detail' | 'pivot'>('detail')
  const [showSql, setShowSql] = useState(false)
  const { kind, problem } = effectiveChart(layout, result, fields)
  const auto = recommend(layout, result, fields)
  // A stable spec, so the chart is only redrawn when it changes.
  const specKey = JSON.stringify(chartSpec(kind, layout))
  const spec = useMemo(() => JSON.parse(specKey) as ChartSpec, [specKey])
  const actions = menu ? pickActions(fields, menu.dimension, menu.value) : []
  const table = kind === 'pivot' || (view === 'pivot' && layout.column) ? 'pivot' : 'detail'

  return (
    <section className="analysis-result" aria-label="分析结果">
      <div className="chart-picker" role="group" aria-label="图表类型">
        <button
          type="button"
          aria-pressed={layout.chart === 'auto'}
          onClick={() => onChart('auto')}
        >
          自动（{CHART_LABEL[auto]}）
        </button>
        {CHARTS.map((c) => {
          const why = chartProblem(c, layout, result, fields)
          return (
            <button
              type="button"
              key={c}
              aria-pressed={layout.chart === c}
              disabled={why !== null}
              title={why ?? undefined}
              onClick={() => onChart(c)}
            >
              {CHART_LABEL[c]}
            </button>
          )
        })}
      </div>
      {problem && (
        <p className="warning" role="note">
          {problem}，已改用表格显示。
        </p>
      )}
      {kind === 'kpi' && <KpiCards result={result} />}
      {kind !== 'kpi' && kind !== 'table' && kind !== 'pivot' && (
        <Chart
          spec={spec}
          result={result}
          onPick={(dimension, value) => setMenu(dimension === PERIOD ? null : { dimension, value })}
          picked={menu ? [menu.value] : []}
        />
      )}
      {menu && (
        <div className="pick-menu" role="group" aria-label={`对「${menu.value}」的操作`}>
          {actions.map((a) => (
            <button
              type="button"
              key={a.label}
              onClick={() => {
                setMenu(null)
                onPick(a)
              }}
            >
              {a.label}
            </button>
          ))}
          <button type="button" className="link" onClick={() => setMenu(null)}>
            取消
          </button>
        </div>
      )}
      {layout.column && kind !== 'pivot' && (
        <div className="tabs" role="tablist" aria-label="表格">
          <button
            type="button"
            role="tab"
            aria-selected={view === 'detail'}
            onClick={() => setView('detail')}
          >
            明细表
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={view === 'pivot'}
            onClick={() => setView('pivot')}
          >
            交叉表
          </button>
        </div>
      )}
      {table === 'pivot' ? (
        <PivotTable result={result} layout={layout} />
      ) : (
        <DetailTable result={withShares(result, layout, fields)} />
      )}
      <p className="lineage">
        口径：{result.lineage.calibers.join('、') || '—'}
        <FreshnessNote list={result.freshness} /> · 共 {result.rows.length} 行
        {result.rows.length >= layout.limit && `（只显示前 ${layout.limit} 行）`}
        {result.truncated && `（结果过多，仅显示前 ${result.rows.length} 行）`}
        {result.sql && (
          <button type="button" className="link" onClick={() => setShowSql((s) => !s)}>
            {showSql ? '隐藏 SQL' : '查看 SQL'}
          </button>
        )}
      </p>
      {showSql && result.sql && <pre className="sql">{result.sql}</pre>}
      <LateWarning list={result.freshness} />
      {result.warnings.map((w) => (
        <p key={w} className="warning" role="note">
          {w}
        </p>
      ))}
    </section>
  )
}

function KpiCards({ result }: { result: QueryResult }) {
  const row = result.rows[0] ?? {}
  return (
    <div className="kpi-cards">
      {result.columns
        .filter((c) => c.role === 'metric' || c.role === 'compare')
        .map((c) => (
          <div className="kpi-card" key={c.name}>
            <div className="muted">{c.label}</div>
            <div className="kpi-value">{formatCell(row[c.name], c)}</div>
          </div>
        ))}
    </div>
  )
}

function DetailTable({ result }: { result: QueryResult }) {
  const total = result.total
  return (
    <div className="result">
      <table aria-label="明细表">
        <thead>
          <tr>
            {result.columns.map((c) => (
              <th key={c.name} scope="col" title={c.caliber ?? undefined}>
                {c.label}
                {c.unit && c.role === 'metric' ? `（${c.unit}）` : ''}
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
        {total && (
          <tfoot>
            <tr>
              {result.columns.map((c, i) => (
                <td key={c.name}>
                  {i === 0 && (total[c.name] ?? null) === null
                    ? '合计'
                    : formatCell(total[c.name], c)}
                </td>
              ))}
            </tr>
          </tfoot>
        )}
      </table>
    </div>
  )
}

function PivotTable({ result, layout }: { result: QueryResult; layout: AnalysisLayout }) {
  const p = pivot(result, layout)
  if (!p) return null
  const many = p.metrics.length > 1
  return (
    <div className="result">
      <table aria-label="交叉表" className="pivot">
        <thead>
          <tr>
            {p.keys.map((k) => (
              <th key={k.name} scope="col" rowSpan={many ? 2 : 1}>
                {k.label}
              </th>
            ))}
            {p.values.map((v) => (
              <th key={v} scope="colgroup" colSpan={p.metrics.length}>
                {v}
                {!many && p.metrics[0] ? ` · ${p.metrics[0].label}` : ''}
              </th>
            ))}
          </tr>
          {many && (
            <tr>
              {p.values.map((v) =>
                p.metrics.map((m) => (
                  <th key={`${v}-${m.name}`} scope="col">
                    {m.label}
                  </th>
                )),
              )}
            </tr>
          )}
        </thead>
        <tbody>
          {p.lines.map((line) => (
            <tr key={JSON.stringify(line.key)}>
              {line.key.map((v, i) => (
                <td key={i}>{String(v ?? '—')}</td>
              ))}
              {line.cells.map((cell, vi) =>
                cell.map((value, mi) => {
                  const m = p.metrics[mi]
                  return <td key={`${vi}-${mi}`}>{m ? formatCell(value, m) : '—'}</td>
                }),
              )}
            </tr>
          ))}
        </tbody>
      </table>
      {p.cut && (
        <p className="warning" role="note">
          列维度的取值超过 50 个，只显示前 50 列。
        </p>
      )}
    </div>
  )
}
