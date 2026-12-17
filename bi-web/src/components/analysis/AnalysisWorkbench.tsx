import { useCallback, useEffect, useState } from 'react'
import { api } from '../../lib/api'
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
import { ConfigZones, FieldList } from './AnalysisConfig'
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
  const [notice, setNotice] = useState<{ text: string; dashboard?: string } | null>(null)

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
        setRun(await api.analysis.run(l))
        setRan(l)
      } catch (e) {
        setError((e as Error).message)
      } finally {
        setBusy(false)
      }
    },
    [fields],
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
    if (next === layout) return
    setHistory((h) => remember(h, layout))
    setLayout(next)
  }
  /** Applies a change and runs it at once (clicked values, undo). */
  const changeAndRun = (next: AnalysisLayout) => {
    change(next)
    void execute(next)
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
    <div className="workbench">
      <div className="page-head">
        <div>
          <button type="button" className="back" onClick={onBack}>
            ← 分析
          </button>
          <h2>
            {title}
            {dirty && <span className="badge warn-badge">未保存</span>}
            {saved?.shared && <span className="badge">已共享</span>}
          </h2>
          {saved && !saved.editable && (
            <p className="muted">
              这是 {saved.owner} 共享的分析，你可以调整后「另存为」自己的分析。
            </p>
          )}
        </div>
        <div className="actions">
          <button type="button" disabled={history.length === 0} onClick={undo}>
            撤销
          </button>
          {canSave && editable && (
            <button type="button" className="primary" onClick={() => setSaving('save')}>
              保存
            </button>
          )}
          {canSave && saved && (
            <button type="button" onClick={() => setSaving('saveAs')}>
              另存为
            </button>
          )}
          {canSave && run && (
            <button type="button" onClick={() => setAdding(true)}>
              添加到看板
            </button>
          )}
          {run && (
            <>
              <button type="button" onClick={() => void exportAs('xlsx')}>
                导出 Excel
              </button>
              <button type="button" onClick={() => void exportAs('csv')}>
                导出 CSV
              </button>
            </>
          )}
        </div>
      </div>
      {dropped.length > 0 && (
        <p className="warning" role="note">
          已去掉你看不到或已删除的：{dropped.join('、')}
        </p>
      )}
      {notice && (
        <p className="notice ok" role="status">
          {notice.text}
          {notice.dashboard && (
            <button
              type="button"
              className="link"
              onClick={() => onOpenDashboard(notice.dashboard ?? '')}
            >
              打开看板
            </button>
          )}
        </p>
      )}
      <div className="workbench-body">
        <FieldList fields={fields} layout={layout} onChange={change} />
        <div className="workbench-main">
          <form
            className="config"
            aria-label="配置"
            onSubmit={(e) => {
              e.preventDefault()
              void execute(layout)
            }}
          >
            <ConfigZones fields={fields} layout={layout} onChange={change} />
            <div className="config-actions">
              <button type="submit" className="primary" disabled={busy}>
                {busy ? '查询中…' : '查询'}
              </button>
              {stale && (
                <span className="warn" role="status">
                  配置已修改，点击查询更新
                </span>
              )}
            </div>
          </form>
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
          {run && (
            <AnalysisResult
              fields={fields}
              layout={shownLayout}
              result={run.result}
              onChart={(chart) => change({ ...layout, chart })}
              onPick={(a) => changeAndRun(a.apply(shownLayout))}
            />
          )}
          {!run && !busy && !error && <p className="empty">选择指标和维度后点击「查询」。</p>}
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
