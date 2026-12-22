import { Code2, Layers } from 'lucide-react'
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
  pivotMatrix,
  type Summary,
  recommend,
  withShares,
  type AnalysisLayout,
  type ChartKind,
  type FieldPanel,
  type PickAction,
} from '../../lib/analysis'
import { formatCell } from '../../lib/format'
import type { ChartSpec, QueryResult } from '../../lib/types'
import { CaliberLineageView } from '../CaliberLineageView'
import { Chart } from '../Chart'
import { FreshnessNote, LateWarning } from '../FreshnessNote'
import { UsageHints, UsageWarnings } from '../UsageNotes'

/**
 * The result of a run: chart picker, the chart (or indicator cards), a menu for a clicked value,
 * the detail or pivot table and the lineage line.
 */
export function AnalysisResult({
  fields,
  layout,
  result,
  summaries = [],
  onChart,
  onPick,
}: {
  fields: FieldPanel
  /** The layout the result was computed for, with the chart currently chosen. */
  layout: AnalysisLayout
  result: QueryResult
  summaries?: Summary[]
  onChart: (kind: ChartKind) => void
  onPick: (action: PickAction) => void
}) {
  const [menu, setMenu] = useState<{ dimension: string; value: string } | null>(null)
  const [view, setView] = useState<'detail' | 'pivot'>('detail')
  const [showLineage, setShowLineage] = useState(false)
  const [showSql, setShowSql] = useState(false)
  const emptyDatasetNames = useMemo(() => new Map<string, string>(), [])
  const { kind, problem } = effectiveChart(layout, result, fields)
  const auto = recommend(layout, result, fields)
  // A stable spec, so the chart is only redrawn when it changes.
  const specKey = JSON.stringify(chartSpec(kind, layout))
  const spec = useMemo(() => JSON.parse(specKey) as ChartSpec, [specKey])
  const actions = menu ? pickActions(fields, menu.dimension, menu.value) : []
  const table = kind === 'pivot' || (view === 'pivot' && layout.column) ? 'pivot' : 'detail'

  return (
    <section
      className="analysis-result flex flex-col gap-4 rounded-2xl border border-border bg-surface p-5 shadow-xs"
      aria-label="分析结果"
    >
      <div
        className="chart-picker flex flex-wrap items-center gap-1.5 rounded-xl bg-surface-secondary/70 p-1.5"
        role="group"
        aria-label="图表类型"
      >
        <button
          type="button"
          aria-pressed={layout.chart === 'auto'}
          onClick={() => onChart('auto')}
          className={`cursor-pointer rounded-lg border-0 px-3 py-1 text-xs transition-all ${
            layout.chart === 'auto'
              ? 'bg-surface font-semibold text-accent shadow-2xs'
              : 'bg-transparent font-medium text-muted hover:text-foreground'
          }`}
        >
          自动（{CHART_LABEL[auto]}）
        </button>
        {CHARTS.map((c) => {
          const why = chartProblem(c, layout, result, fields)
          const active = layout.chart === c
          return (
            <button
              type="button"
              key={c}
              aria-pressed={active}
              disabled={why !== null}
              title={why ?? undefined}
              onClick={() => onChart(c)}
              className={`cursor-pointer rounded-lg border-0 px-3 py-1 text-xs transition-all disabled:cursor-not-allowed disabled:opacity-40 ${
                active
                  ? 'bg-surface font-semibold text-accent shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              {CHART_LABEL[c]}
            </button>
          )
        })}
      </div>

      {problem && (
        <p className="warning m-0" role="note">
          {problem}，已改用表格显示。
        </p>
      )}

      <UsageWarnings notes={result.notes} />

      {kind === 'kpi' && <KpiCards result={result} />}

      {kind !== 'kpi' && kind !== 'table' && kind !== 'pivot' && (
        <div className="rounded-xl border border-separator/80 bg-surface-secondary/25 p-3">
          <Chart
            spec={spec}
            result={result}
            onPick={(dimension, value) =>
              setMenu(dimension === PERIOD ? null : { dimension, value })
            }
            picked={menu ? [menu.value] : []}
          />
        </div>
      )}

      {menu && (
        <div
          className="pick-menu flex flex-wrap items-center gap-1.5 rounded-xl border border-accent/25 bg-accent-soft/50 px-3 py-2 text-xs"
          role="group"
          aria-label={`对「${menu.value}」的操作`}
        >
          {actions.map((a) => (
            <button
              type="button"
              key={a.label}
              onClick={() => {
                setMenu(null)
                onPick(a)
              }}
              className="cursor-pointer rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-foreground transition-colors hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground"
            >
              {a.label}
            </button>
          ))}
          <button
            type="button"
            className="link ml-auto cursor-pointer border-0 bg-transparent px-1.5 py-0.5 text-xs text-muted hover:text-foreground"
            onClick={() => setMenu(null)}
          >
            取消
          </button>
        </div>
      )}

      {layout.column && kind !== 'pivot' && (
        <div
          className="tabs inline-flex w-fit items-center gap-1 rounded-xl bg-surface-secondary p-1"
          role="tablist"
          aria-label="表格"
        >
          <button
            type="button"
            role="tab"
            aria-selected={view === 'detail'}
            onClick={() => setView('detail')}
            className={`cursor-pointer rounded-lg border-0 px-3 py-1 text-xs transition-all ${
              view === 'detail'
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            明细表
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={view === 'pivot'}
            onClick={() => setView('pivot')}
            className={`cursor-pointer rounded-lg border-0 px-3 py-1 text-xs transition-all ${
              view === 'pivot'
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            交叉表
          </button>
        </div>
      )}

      {table === 'pivot' ? (
        <PivotTable result={result} layout={layout} summaries={summaries} />
      ) : (
        <DetailTable result={withShares(result, layout, fields)} />
      )}

      <p className="lineage bi-num m-0 flex flex-wrap items-center gap-1.5 text-xs text-muted">
        <span>口径：{result.lineage.calibers.join('、') || '—'}</span>
        <FreshnessNote list={result.freshness} />
        <span>· 共 {result.rows.length} 行</span>
        {result.rows.length >= layout.limit && <span>（只显示前 {layout.limit} 行）</span>}
        {result.truncated && <span>（结果过多，仅显示前 {result.rows.length} 行）</span>}
        <button
          type="button"
          className="link ml-2 inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
          onClick={() => setShowLineage((s) => !s)}
        >
          <Layers className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{showLineage ? '收起口径溯源' : '口径溯源'}</span>
        </button>
        {result.sql && (
          <button
            type="button"
            className="link ml-2 inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
            onClick={() => setShowSql((s) => !s)}
          >
            <Code2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{showSql ? '隐藏 SQL' : '查看 SQL'}</span>
          </button>
        )}
      </p>

      {showLineage && (
        <div className="rounded-xl border border-separator bg-surface-secondary/35 p-4">
          <CaliberLineageView
            lineage={result.lineage}
            sql={null}
            freshness={result.freshness}
            datasetNames={emptyDatasetNames}
            cached={result.cached}
            compact
          />
        </div>
      )}

      {showSql && result.sql && (
        <pre className="sql m-0 max-h-60 overflow-auto rounded-xl border border-separator bg-surface-secondary p-3.5 font-mono text-xs text-foreground">
          {result.sql}
        </pre>
      )}
      <UsageHints notes={result.notes} />
      <LateWarning list={result.freshness} />
      {result.warnings.map((w) => (
        <p key={w} className="warning m-0" role="note">
          {w}
        </p>
      ))}
    </section>
  )
}

function KpiCards({ result }: { result: QueryResult }) {
  const row = result.rows[0] ?? {}
  return (
    <div className="kpi-cards grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      {result.columns
        .filter((c) => c.role === 'metric' || c.role === 'compare')
        .map((c) => (
          <div
            className="kpi-card rounded-2xl border border-border bg-surface-secondary/50 p-4"
            key={c.name}
          >
            <div className="muted text-xs font-medium text-muted">{c.label}</div>
            <div className="kpi-value bi-num mt-1.5 text-2xl font-bold tracking-tight text-foreground">
              {formatCell(row[c.name], c)}
            </div>
          </div>
        ))}
    </div>
  )
}

function DetailTable({ result }: { result: QueryResult }) {
  const total = result.total
  return (
    <div className="result bi-table-wrap">
      <table className="bi-table" aria-label="明细表">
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
                <td key={c.name} className="bi-num">
                  {formatCell(row[c.name], c)}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
        {total && (
          <tfoot className="bg-surface-secondary/70 font-semibold">
            <tr>
              {result.columns.map((c, i) => (
                <td key={c.name} className="bi-num border-t border-separator px-3.5 py-2.5">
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

function PivotTable({
  result,
  layout,
  summaries,
}: {
  result: QueryResult
  layout: AnalysisLayout
  summaries: Summary[]
}) {
  const [flipped, setFlipped] = useState(false)
  const p = pivot(result, layout)
  if (!p || !layout.column) return null
  const matrix = pivotMatrix(p, layout.column, summaries, flipped)
  const label = flipped
    ? result.columns.find((c) => c.name === layout.column)?.label
    : p.keys.map((k) => k.label).join(' / ')
  return (
    <div className="result flex flex-col gap-2">
      <div className="bi-inline-row flex-wrap">
        <button
          type="button"
          className="bi-link-btn"
          aria-pressed={flipped}
          onClick={() => setFlipped(!flipped)}
        >
          行列转置
        </button>
        {summaries.length > 0 && (
          <span className="text-xs text-muted">
            小计与合计按筛选后的完整指标口径重新计算，窗口与分析计算列不重复汇总。
          </span>
        )}
      </div>
      <div className="bi-table-wrap">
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
