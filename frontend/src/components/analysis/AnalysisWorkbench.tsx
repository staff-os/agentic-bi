import { Button } from '@heroui/react'
import {
  ArrowLeft,
  CopyPlus,
  Download,
  FileSpreadsheet,
  LayoutDashboard,
  Play,
  Save,
  Undo2,
} from 'lucide-react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { SemanticQuery } from '../../lib/dashboard'
import {
  effectiveChart,
  layoutProblem,
  remember,
  widgetChart,
  type AnalysisLayout,
  type AnalysisRun,
  type FieldPanel,
  type OpenedAnalysis,
} from '../../lib/analysis'
import { AddToDashboardDialog } from '../dashboard/AddToDashboardDialog'
import { saveFile } from '../dashboard/viewerHooks'
import { EmptyState, StatusChip } from '../ui'
import { ConfigZones, FieldList } from './AnalysisConfig'
import { Calculations } from './Calculations'
import { SeriesPanel } from './SeriesPanel'
import { AnalysisResult } from './AnalysisResult'
import { SaveAnalysisDialog } from './SaveAnalysisDialog'

/** The layout without the chart: changing only the chart needs no new query. */
const queryKey = (l: AnalysisLayout) => JSON.stringify({ ...l, chart: 'auto' })

/**
 * 分析台: pick fields into the configuration, run it, look at the chart and table, click values
 * to narrow or drill, undo, save, add to a dashboard and export.
 */
export function AnalysisWorkbench({
  fields,
  opened,
  initial,
  dropped,
  originQuery,
  canSave,
  onBack,
  onOpenDashboard,
}: {
  fields: FieldPanel
  /** The saved analysis being edited, or null for a new one. */
  opened: OpenedAnalysis | null
  initial: AnalysisLayout
  /** Fields left out when opening, to tell the user. */
  dropped: string[]
  /** Original AI-generated query when opened via 「在分析中打开」; used for sanitized diff flywheel. */
  originQuery?: SemanticQuery | null
  canSave: boolean
  onBack: () => void
  onOpenDashboard: (id: string) => void
}) {
  const [saved, setSaved] = useState<OpenedAnalysis | null>(opened)
  const [layout, setLayout] = useState<AnalysisLayout>(initial)
  const [savedLayout, setSavedLayout] = useState<AnalysisLayout | null>(opened ? initial : null)
  const [history, setHistory] = useState<AnalysisLayout[]>([])
  const [run, setRun] = useState<AnalysisRun | null>(null)
  const [ran, setRan] = useState<AnalysisLayout | null>(null)
  const [busy, setBusy] = useState(
    initial.metrics.length > 0 && layoutProblem(fields, initial) === null,
  )
  const [error, setError] = useState<string | null>(null)
  const [saving, setSaving] = useState<'save' | 'saveAs' | null>(null)
  const [adding, setAdding] = useState(false)
  const [flipped, setFlipped] = useState(false)
  const [notice, setNotice] = useState<{ text: string; dashboard?: string } | null>(null)
  const reportedDiffKeys = useRef<Set<string>>(new Set())

  const execute = useCallback(
    async (l: AnalysisLayout) => {
      const problem = layoutProblem(fields, l)
      if (problem) {
        setError(problem)
        return
      }
      setBusy(true)
      setError(null)
      try {
        const res = await api.analysis.run(l)
        setRun(res)
        setRan(l)
        if (originQuery && res.query) {
          const editedKey = queryKey(l)
          if (editedKey !== queryKey(initial) && !reportedDiffKeys.current.has(editedKey)) {
            reportedDiffKeys.current.add(editedKey)
            void api.learning
              .recordQueryDifference({
                datasetKey: res.result.lineage?.datasets?.[0] ?? undefined,
                original: originQuery,
                edited: res.query,
              })
              .catch(() => undefined)
          }
        }
      } catch (e) {
        setError((e as Error).message)
      } finally {
        setBusy(false)
      }
    },
    [fields, initial, originQuery],
  )

  // Opening a saved analysis or an answer runs it once.
  useEffect(() => {
    if (initial.metrics.length === 0 || layoutProblem(fields, initial)) return
    let live = true
    api.analysis.run(initial).then(
      (r) => {
        if (!live) return
        setRun(r)
        setRan(initial)
        setBusy(false)
      },
      (e: Error) => {
        if (!live) return
        setError(e.message)
        setBusy(false)
      },
    )
    return () => {
      live = false
    }
  }, [initial, fields])

  const change = (next: AnalysisLayout) => {
    if (next === layout) return next
    setHistory((h) => remember(h, layout))
    const allowed = [...next.rows, next.column, next.time.grain ? 'period' : null]
    const calculations = next.calculations?.filter(
      (c) => next.metrics.includes(c.metric) && c.by.every((k) => allowed.includes(k)),
    )
    const cleaned = calculations ? { ...next, calculations } : next
    setLayout(cleaned)
    return cleaned
  }
  /** Applies a change and runs it at once (clicked values, undo). */
  const changeAndRun = (next: AnalysisLayout) => {
    void execute(change(next))
  }
  const undo = () => {
    const prev = history[history.length - 1]
    if (!prev) return
    setHistory((h) => h.slice(0, -1))
    setLayout(prev)
    if (queryKey(prev) !== (ran ? queryKey(ran) : '')) void execute(prev)
  }

  const title = saved?.title ?? '未命名分析'
  const dirty = savedLayout === null || JSON.stringify(savedLayout) !== JSON.stringify(layout)
  const stale = run !== null && ran !== null && queryKey(ran) !== queryKey(layout)
  const shownLayout = ran ? { ...ran, chart: layout.chart } : layout
  const editable = saved === null || saved.editable

  const exportAs = async (format: 'xlsx' | 'csv') => {
    if (!ran) return
    setError(null)
    try {
      const file = await api.analysis.export(ran, format, title)
      saveFile(file.blob, file.fileName)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const widget =
    run && ran
      ? widgetChart(effectiveChart(shownLayout, run.result, fields).kind, shownLayout)
      : null

  return (
    <div className="workbench flex flex-col gap-4">
      <div className="page-head flex flex-wrap items-start justify-between gap-4 border-b border-separator pb-4">
        <div className="min-w-0 flex-1">
          <Button
            type="button"
            variant="ghost"
            size="sm"
            aria-label="← 分析"
            className="back mb-1.5 -ml-2 h-7 gap-1.5 px-2 text-xs text-muted hover:text-foreground"
            onPress={onBack}
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            <span>分析</span>
          </Button>
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="m-0 text-xl font-semibold tracking-tight text-foreground">{title}</h2>
            {dirty && (
              <StatusChip color="warning" className="warn-badge">
                未保存
              </StatusChip>
            )}
            {saved?.shared && <StatusChip color="accent">已共享</StatusChip>}
          </div>
          {saved && !saved.editable && (
            <p className="muted mt-1 mb-0 text-xs text-muted">
              这是 {saved.owner} 共享的分析，你可以调整后「另存为」自己的分析。
            </p>
          )}
        </div>

        <div className="actions flex flex-wrap items-center gap-2">
          <Button
            type="button"
            variant="secondary"
            size="sm"
            className="gap-1.5"
            isDisabled={history.length === 0}
            onPress={undo}
          >
            <Undo2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>撤销</span>
          </Button>
          {canSave && editable && (
            <Button
              type="button"
              variant="primary"
              size="sm"
              className="primary gap-1.5"
              onPress={() => setSaving('save')}
            >
              <Save className="h-3.5 w-3.5" aria-hidden="true" />
              <span>保存</span>
            </Button>
          )}
          {canSave && saved && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => setSaving('saveAs')}
            >
              <CopyPlus className="h-3.5 w-3.5" aria-hidden="true" />
              <span>另存为</span>
            </Button>
          )}
          {canSave && run && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => setAdding(true)}
            >
              <LayoutDashboard className="h-3.5 w-3.5" aria-hidden="true" />
              <span>添加到看板</span>
            </Button>
          )}
          {run && (
            <>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                className="gap-1.5"
                onPress={() => void exportAs('xlsx')}
              >
                <FileSpreadsheet className="h-3.5 w-3.5" aria-hidden="true" />
                <span>导出 Excel</span>
              </Button>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                className="gap-1.5"
                onPress={() => void exportAs('csv')}
              >
                <Download className="h-3.5 w-3.5" aria-hidden="true" />
                <span>导出 CSV</span>
              </Button>
            </>
          )}
        </div>
      </div>

      {dropped.length > 0 && (
        <p className="warning m-0" role="note">
          以下内容没有带入（暂不支持、已删除或你无权查看）：{dropped.join('、')}
        </p>
      )}

      {notice && (
        <p className="notice ok m-0 flex flex-wrap items-center gap-2" role="status">
          <span>{notice.text}</span>
          {notice.dashboard && (
            <button
              type="button"
              className="link cursor-pointer border-0 bg-transparent p-0 font-semibold text-accent hover:underline"
              onClick={() => onOpenDashboard(notice.dashboard ?? '')}
            >
              打开看板
            </button>
          )}
        </p>
      )}

      <div className="workbench-body grid gap-4 lg:grid-cols-[260px_1fr]">
        <FieldList fields={fields} layout={layout} onChange={change} />
        <div className="workbench-main flex min-w-0 flex-col gap-4">
          <form
            className="config flex flex-col gap-3 rounded-2xl border border-border bg-surface p-4 shadow-xs"
            aria-label="配置"
            onSubmit={(e) => {
              e.preventDefault()
              void execute(layout)
            }}
          >
            <ConfigZones fields={fields} layout={layout} onChange={change} />
            <Calculations layout={layout} fields={fields} change={change} />
            <div className="config-actions flex flex-wrap items-center gap-3 border-t border-separator/70 pt-3">
              <Button
                type="submit"
                variant="primary"
                size="sm"
                className="primary gap-1.5"
                isDisabled={busy}
              >
                <Play className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{busy ? '查询中…' : '查询'}</span>
              </Button>
              {stale && (
                <span
                  className="warn text-xs font-medium text-warning-soft-foreground"
                  role="status"
                >
                  配置已修改，点击查询更新
                </span>
              )}
            </div>
          </form>

          {layout.metrics.length > 0 && (
            <SeriesPanel
              key={JSON.stringify([layout.metrics, layout.filters])}
              layout={layout}
              fields={fields}
            />
          )}
          {error && (
            <p className="error m-0" role="alert">
              {error}
            </p>
          )}

          {run && (
            <AnalysisResult
              fields={fields}
              layout={shownLayout}
              result={run.result}
              summaries={run.summaries}
              flipped={flipped}
              onFlip={setFlipped}
              onChart={(chart) => change({ ...layout, chart })}
              onPick={(a) => changeAndRun(a.apply(shownLayout))}
            />
          )}

          {!run && !busy && !error && <EmptyState title="选择指标和维度后点击「查询」。" />}
        </div>
      </div>

      {saving && (
        <SaveAnalysisDialog
          mode={saving}
          current={saved}
          layout={layout}
          onSaved={(a) => {
            setSaved(a)
            setSavedLayout(layout)
            setNotice({ text: `已保存「${a.title}」` })
          }}
          onClose={() => setSaving(null)}
        />
      )}
      {adding && run && widget && (
        <AddToDashboardDialog
          query={run.query}
          chart={widget.spec}
          calculations={ran?.calculations}
          pivot={
            widget.spec.type === 'pivot' && ran?.column
              ? { column: ran.column, total: ran.total, flipped }
              : undefined
          }
          note={widget.note}
          onDone={(id, name) =>
            setNotice({ text: `已加入「${name}」的草稿，发布后其他人可见。`, dashboard: id })
          }
          onClose={() => setAdding(false)}
        />
      )}
    </div>
  )
}
