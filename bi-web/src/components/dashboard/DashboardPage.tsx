import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  HEIGHTS,
  STATUS_LABEL,
  VISIBILITY_LABEL,
  WIDTHS,
  clock,
  copyWidget,
  initialState,
  moveWidget,
  newWidgetId,
  replaceWidget,
  stateFor,
  toggleLinkage,
  visibleSpec,
  type DashboardSpec,
  type DashboardView,
  type FilterState,
  type Height,
  type Visibility,
  type Widget,
} from '../../lib/dashboard'
import {
  AUTO_REFRESH,
  autoRefreshLabel,
  dashboardLink,
  decodeView,
  encodeView,
  exportRequest,
  freshnessSummary,
  withDrill,
} from '../../lib/dashboardView'
import { formatTime } from '../../lib/datasource'
import { shortDay, type DataFreshness } from '../../lib/freshness'
import { alertFromWidget, newSubscription } from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { AlertDialog } from '../monitor/AlertDialog'
import { SubscribeDialog } from '../monitor/SubscribeDialog'
import { FilterBar } from './FilterBar'
import { FilterDialog } from './FilterDialog'
import { WidgetCard } from './WidgetCard'
import { WidgetDialog } from './WidgetDialog'
import { saveFile, useAutoReload, usePresentation } from './viewerHooks'

type Editing = { kind: 'new' } | { kind: 'edit'; widget: Widget } | { kind: 'filters' } | null

/** One dashboard: viewing with filters, or editing its draft. */
export function DashboardPage({
  id,
  me,
  canSubscribe,
  catalog,
  onBack,
  onAsk,
  initialView = null,
}: {
  id: string
  me: string
  /** The caller may create subscriptions and alerts. */
  canSubscribe: boolean
  catalog: Catalog | null
  onBack: () => void
  onAsk: (question: string) => void
  /** The view parameter of the link the page was opened with, applied once on load. */
  initialView?: string | null
}) {
  const [view, setView] = useState<DashboardView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState<DashboardSpec | null>(null)
  const [visibility, setVisibility] = useState<Visibility>('PRIVATE')
  const [dirty, setDirty] = useState(false)
  const [busy, setBusy] = useState(false)
  const [state, setState] = useState<FilterState>({ dimensions: {}, linkage: {} })
  const [refresh, setRefresh] = useState(0)
  const [dialog, setDialog] = useState<Editing>(null)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [monitor, setMonitor] = useState<
    { kind: 'subscribe' } | { kind: 'alert'; widget: Widget } | null
  >(null)
  const [freshness, setFreshness] = useState<Record<string, DataFreshness[]>>({})
  const [exportMenu, setExportMenu] = useState(false)
  const [exporting, setExporting] = useState(false)
  const pageRef = useRef<HTMLDivElement>(null)
  const pendingView = useRef(initialView)
  const viewed = view && !editing ? visibleSpec(view) : null
  const auto = useAutoReload(viewed?.autoRefresh ?? 0)
  const presentation = usePresentation(pageRef)
  const onFreshness = useCallback(
    (widget: string, list: DataFreshness[]) => setFreshness((f) => ({ ...f, [widget]: list })),
    [],
  )

  const load = useCallback(
    (keepState: boolean) =>
      api.dashboards.get(id).then(
        (v) => {
          setView(v)
          const spec = visibleSpec(v)
          if (spec && !keepState) {
            const start = initialState(spec)
            const link = pendingView.current
            pendingView.current = null
            if (link && v.published) {
              const decoded = decodeView(link, v.published, start)
              setState(decoded.state)
              if (decoded.dropped) {
                setNotice({ ok: false, text: '链接中的部分筛选已失效，已按默认值显示。' })
              }
            } else setState(start)
          }
          setVisibility(v.visibility)
          // Open a never-published dashboard of one's own in edit mode.
          if (!keepState && v.canEdit && !v.published) {
            setEditing(true)
            setDraft(v.draft ?? null)
          }
        },
        (e: Error) => setError(e.message),
      ),
    [id],
  )

  useEffect(() => {
    void load(false)
  }, [load])

  // The address follows the view, so reloading the page or copying the address keeps it.
  const viewParam = viewed ? encodeView(stateFor(state, viewed), viewed) : null
  useEffect(() => {
    if (!viewed) return
    window.history.replaceState(
      null,
      '',
      dashboardLink(window.location.pathname, id, viewParam ?? ''),
    )
  }, [id, viewed, viewParam])
  useEffect(() => () => window.history.replaceState(null, '', window.location.pathname), [])

  // Leaving the page with unsaved edits asks first.
  useEffect(() => {
    if (!dirty) return
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [dirty])

  if (error) {
    return (
      <>
        <button type="button" className="back" onClick={onBack}>
          ← 看板
        </button>
        <p role="alert">{error}</p>
      </>
    )
  }
  if (!view) return <p role="status">加载中…</p>

  const shown = editing ? draft : visibleSpec(view)
  const edit = (next: DashboardSpec) => {
    setDraft(next)
    setDirty(true)
  }

  const save = async (): Promise<DashboardView | null> => {
    if (!draft) return null
    setBusy(true)
    setNotice(null)
    try {
      let v = await api.dashboards.save(id, view.version, draft)
      if (visibility !== v.visibility) v = await api.dashboards.setVisibility(id, visibility)
      setView(v)
      setDraft(v.draft ?? draft)
      setDirty(false)
      setNotice({ ok: true, text: '草稿已保存。发布后其他人才能看到这些修改。' })
      return v
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
      if (e instanceof ApiError && e.code === 'CONFLICT') void load(true)
      return null
    } finally {
      setBusy(false)
    }
  }

  const publish = async () => {
    const saved = dirty || visibility !== view.visibility ? await save() : view
    if (!saved) return
    setBusy(true)
    try {
      const v = await api.dashboards.publish(id, saved.version)
      setView(v)
      setDraft(v.draft ?? null)
      setEditing(false)
      setNotice({
        ok: true,
        text:
          v.visibility === 'TENANT'
            ? '已发布。团队成员打开看板时，看到的是按各自数据权限计算的数字。'
            : '已发布。可见范围为「仅自己」，改成「全员可见」后团队成员才能看到。',
      })
      setRefresh((r) => r + 1)
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  const remove = async () => {
    setBusy(true)
    try {
      await api.dashboards.remove(id)
      setDirty(false)
      onBack()
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
      setBusy(false)
    }
  }

  const leaveEdit = () => {
    if (dirty && !window.confirm('有未保存的修改，确定放弃吗？')) return
    setEditing(false)
    setDirty(false)
    setDraft(view.draft ?? null)
    setVisibility(view.visibility)
    if (!view.published) onBack()
  }

  const copyLink = async () => {
    if (!viewed) return
    if (viewParam === null) {
      setNotice({ ok: false, text: '筛选过多，无法生成链接。' })
      return
    }
    const url = dashboardLink(window.location.origin + window.location.pathname, id, viewParam)
    try {
      await navigator.clipboard.writeText(url)
      setNotice({ ok: true, text: '已复制链接：对方打开时看到同样的筛选，数据按对方的权限计算。' })
    } catch {
      setNotice({ ok: true, text: `无法写入剪贴板，请手动复制：${url}` })
    }
  }

  const exportXlsx = async () => {
    if (!viewed) return
    setExportMenu(false)
    setExporting(true)
    setNotice(null)
    try {
      const file = await api.dashboards.exportXlsx(
        id,
        exportRequest(stateFor(state, viewed), false),
      )
      saveFile(file.blob, file.fileName)
      setNotice({
        ok: true,
        text: `已导出 ${file.fileName}：每个组件一个工作表，数据按你的权限计算。`,
      })
    } catch (e) {
      setNotice({ ok: false, text: `导出失败：${(e as Error).message}` })
    } finally {
      setExporting(false)
    }
  }

  const widgets = shown?.widgets ?? []
  const dataWidgets = widgets.filter((w) => w.kind !== 'text')
  const summary =
    !editing && dataWidgets.length > 0 && dataWidgets.every((w) => freshness[w.id])
      ? freshnessSummary(dataWidgets.map((w) => freshness[w.id] ?? []))
      : null
  const autoLabel = autoRefreshLabel(viewed?.autoRefresh)
  const presenting = presentation.presenting
  // What the server holds for the version being shown; requests may only use its filters.
  const stored = editing ? (view.draft ?? null) : visibleSpec(view)
  const toolbar = (w: Widget, i: number) => {
    if (!editing || !draft) return undefined
    const setLayout = (patch: Partial<Widget['layout']>) =>
      edit({
        ...draft,
        widgets: replaceWidget(draft.widgets, { ...w, layout: { ...w.layout, ...patch } }),
      })
    const name = w.title || '组件'
    return (
      <div className="widget-tools" role="group" aria-label={`${name}的布局`}>
        <select
          aria-label={`${name}的宽度`}
          value={w.layout.w}
          onChange={(e) => setLayout({ w: Number(e.target.value) })}
        >
          {WIDTHS.map((x) => (
            <option key={x.w} value={x.w}>
              宽 {x.label}
            </option>
          ))}
        </select>
        <select
          aria-label={`${name}的高度`}
          value={w.layout.h}
          onChange={(e) => setLayout({ h: e.target.value as Height })}
        >
          {HEIGHTS.map((x) => (
            <option key={x.h} value={x.h}>
              高 {x.label}
            </option>
          ))}
        </select>
        <button
          type="button"
          disabled={i === 0}
          aria-label={`前移${name}`}
          onClick={() => edit({ ...draft, widgets: moveWidget(draft.widgets, i, -1) })}
        >
          ←
        </button>
        <button
          type="button"
          disabled={i === widgets.length - 1}
          aria-label={`后移${name}`}
          onClick={() => edit({ ...draft, widgets: moveWidget(draft.widgets, i, 1) })}
        >
          →
        </button>
        <button type="button" onClick={() => setDialog({ kind: 'edit', widget: w })}>
          编辑
        </button>
        <button
          type="button"
          disabled={draft.widgets.length >= 30}
          onClick={() => edit({ ...draft, widgets: copyWidget(draft.widgets, i) })}
        >
          复制
        </button>
        <button
          type="button"
          className="danger"
          aria-label={`删除${name}`}
          onClick={() => edit({ ...draft, widgets: draft.widgets.filter((x) => x.id !== w.id) })}
        >
          删除
        </button>
      </div>
    )
  }

  return (
    <div className={`dashboard-page${presenting ? ' presenting' : ''}`} ref={pageRef}>
      <p className="sr-only" role="status">
        {presenting ? '已进入全屏展示，按 Esc 退出' : ''}
      </p>
      {!presenting && (
        <button type="button" className="back" onClick={editing ? leaveEdit : onBack}>
          ← 看板
        </button>
      )}
      <div className="page-head">
        <h2>{shown?.title ?? '看板'}</h2>
        <span className={`badge db-${view.status.toLowerCase()}`}>{STATUS_LABEL[view.status]}</span>
        <span className="badge">{VISIBILITY_LABEL[view.visibility]}</span>
        <div className="head-actions">
          {!editing && (
            <button
              type="button"
              onClick={() => {
                setRefresh((r) => r + 1)
                auto.touch()
              }}
            >
              刷新
            </button>
          )}
          {!editing && (
            <button
              type="button"
              aria-pressed={presenting}
              onClick={presenting ? presentation.exit : presentation.enter}
            >
              {presenting ? '退出全屏' : '全屏'}
            </button>
          )}
          {!editing && !presenting && view.published && (
            <div className="export-menu">
              <button
                type="button"
                aria-expanded={exportMenu}
                disabled={exporting}
                onClick={() => setExportMenu((m) => !m)}
              >
                {exporting ? '导出中…' : '导出 ▾'}
              </button>
              {exportMenu && (
                <ul className="menu" role="menu" aria-label="导出">
                  <li role="none">
                    <button type="button" role="menuitem" onClick={() => void exportXlsx()}>
                      导出 Excel
                    </button>
                  </li>
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      onClick={() => {
                        setExportMenu(false)
                        window.print()
                      }}
                    >
                      打印 / 另存为 PDF
                    </button>
                  </li>
                </ul>
              )}
            </div>
          )}
          {!editing && !presenting && view.published && (
            <button type="button" onClick={() => void copyLink()}>
              复制链接
            </button>
          )}
          {!editing && !presenting && canSubscribe && view.published && (
            <button type="button" onClick={() => setMonitor({ kind: 'subscribe' })}>
              订阅
            </button>
          )}
          {!editing && !presenting && view.canEdit && (
            <button
              type="button"
              className="primary"
              onClick={() => {
                setDraft(view.draft ?? null)
                setEditing(true)
                setNotice(null)
              }}
            >
              编辑
            </button>
          )}
          {editing && (
            <>
              <button type="button" onClick={leaveEdit}>
                退出编辑
              </button>
              <button type="button" disabled={busy || !dirty} onClick={() => void save()}>
                保存草稿
              </button>
              <button
                type="button"
                className="primary"
                disabled={busy || (draft?.widgets.length ?? 0) === 0}
                onClick={() => void publish()}
              >
                发布
              </button>
              <button type="button" className="danger" onClick={() => setConfirmDelete(true)}>
                删除
              </button>
            </>
          )}
        </div>
      </div>
      {!editing && shown?.description && <p className="muted">{shown.description}</p>}
      {!editing && shown && (
        <p className="db-status muted small">
          {summary?.through && (
            <span
              className={summary.late.length > 0 ? 'freshness late' : 'freshness'}
              title={summary.detail}
            >
              数据截至 {shortDay(summary.through)} ·{' '}
            </span>
          )}
          已更新 {clock(auto.updatedAt)}
          {autoLabel && ` · ${autoLabel}`}
          {autoLabel && auto.paused && '（已暂停：页面不在前台）'}
        </p>
      )}
      {summary && summary.late.length > 0 && (
        <p className="notice bad" role="status">
          数据延迟：
          {summary.late.map((f) => f.note ?? `${f.name}未按时更新`).join('；')}
        </p>
      )}
      {view.publishedAt && !editing && !presenting && (
        <p className="muted small">
          {view.owner} 创建 · 第 {view.publishedVersion} 版，{view.publishedBy} 于{' '}
          {formatTime(view.publishedAt)} 发布
        </p>
      )}
      {notice && (
        <p className={`notice ${notice.ok ? 'ok' : 'bad'}`} role={notice.ok ? 'status' : 'alert'}>
          {notice.text}
        </p>
      )}
      {confirmDelete && (
        <div className="confirm" role="alertdialog" aria-label="确认删除看板">
          <p>删除后看板和其中的组件都无法恢复，已共享给团队的看板也会一并消失。确定删除吗？</p>
          <div className="actions">
            <button type="button" onClick={() => setConfirmDelete(false)}>
              取消
            </button>
            <button type="button" className="danger" disabled={busy} onClick={() => void remove()}>
              删除看板
            </button>
          </div>
        </div>
      )}
      {editing && draft && (
        <div className="dashboard-settings">
          <div className="field">
            <label htmlFor="db-title">名称</label>
            <input
              id="db-title"
              value={draft.title}
              maxLength={64}
              onChange={(e) => edit({ ...draft, title: e.target.value })}
            />
          </div>
          <div className="field grow">
            <label htmlFor="db-desc">描述</label>
            <input
              id="db-desc"
              value={draft.description}
              maxLength={500}
              onChange={(e) => edit({ ...draft, description: e.target.value })}
            />
          </div>
          <div className="field">
            <label htmlFor="db-auto">自动刷新</label>
            <select
              id="db-auto"
              aria-describedby="db-auto-hint"
              value={draft.autoRefresh ?? 0}
              onChange={(e) => edit({ ...draft, autoRefresh: Number(e.target.value) })}
            >
              {AUTO_REFRESH.map((o) => (
                <option key={o.minutes} value={o.minutes}>
                  {o.label}
                </option>
              ))}
            </select>
            <span id="db-auto-hint" className="muted small">
              查看时按此间隔重新取数；数据没有变化时用缓存，不增加数据源压力。
            </span>
          </div>
          <fieldset>
            <legend>可见范围</legend>
            {(['TENANT', 'PRIVATE'] as Visibility[]).map((v) => (
              <label key={v} className="radio">
                <input
                  type="radio"
                  name="visibility"
                  checked={visibility === v}
                  onChange={() => {
                    setVisibility(v)
                    setDirty(true)
                  }}
                />
                {VISIBILITY_LABEL[v]}
              </label>
            ))}
          </fieldset>
        </div>
      )}
      {shown && (
        <FilterBar
          key={editing ? 'edit' : 'view'}
          dashboardId={id}
          spec={shown}
          state={state}
          catalog={catalog}
          rowFiltered={view.rowFiltered}
          onChange={setState}
          onReset={() => setState(initialState(shown))}
          configure={
            editing && catalog ? (
              <button type="button" onClick={() => setDialog({ kind: 'filters' })}>
                设置筛选器
              </button>
            ) : undefined
          }
        />
      )}
      {widgets.length === 0 && (
        <p className="empty">
          {editing
            ? '看板还没有组件。点击「添加组件」，或在问数里把答案加到这个看板。'
            : '这个看板还没有组件。'}
        </p>
      )}
      <div className="dashboard-grid">
        {widgets.map((w, i) => (
          <WidgetCard
            key={`${w.id}-${editing ? 'd' : 'p'}`}
            dashboardId={id}
            widget={w}
            state={stored ? stateFor(state, stored) : state}
            refresh={refresh}
            reload={auto.reload}
            stagger={i * 200}
            draft={editing}
            unsaved={editing && isNew(w, view)}
            catalog={catalog}
            onPick={(dim, value) =>
              setState((s) => ({ ...s, linkage: toggleLinkage(s.linkage, dim, value) }))
            }
            onAsk={onAsk}
            onDrill={
              editing
                ? undefined
                : (path) => setState((s) => ({ ...s, drill: withDrill(s.drill, w.id, path) }))
            }
            onFreshness={onFreshness}
            onAlert={
              !editing && canSubscribe && catalog && w.kind === 'kpi'
                ? () => setMonitor({ kind: 'alert', widget: w })
                : undefined
            }
            toolbar={toolbar(w, i)}
          />
        ))}
      </div>
      {editing && draft && catalog && (
        <div className="actions">
          <button
            type="button"
            disabled={draft.widgets.length >= 30}
            onClick={() => setDialog({ kind: 'new' })}
          >
            + 添加组件
          </button>
          {draft.widgets.length >= 30 && <span className="muted">一个看板最多 30 个组件</span>}
        </div>
      )}
      {dirty && editing && (
        <p className="muted" role="status">
          有未保存的修改。新增的筛选器和组件保存草稿后才会生效。
        </p>
      )}
      {monitor?.kind === 'subscribe' && view.published && (
        <SubscribeDialog
          me={me}
          dashboard={id}
          title={view.published.title}
          widgets={view.published.widgets}
          filters={stateFor(state, view.published)}
          catalog={catalog}
          initial={newSubscription(view.published.title, me)}
          onSaved={(item) =>
            setNotice({
              ok: true,
              text: `已订阅「${item.name}」（${item.cadence}），可在「订阅与告警」中管理。`,
            })
          }
          onClose={() => setMonitor(null)}
        />
      )}
      {monitor?.kind === 'alert' && catalog && (
        <AlertDialog
          me={me}
          catalog={catalog}
          initial={alertFromWidget(monitor.widget, me)}
          onSaved={(item) =>
            setNotice({
              ok: true,
              text: `已新建告警「${item.name}」（${item.cadence}），可在「订阅与告警」中管理。`,
            })
          }
          onClose={() => setMonitor(null)}
        />
      )}
      {dialog?.kind === 'filters' && draft && catalog && (
        <FilterDialog
          catalog={catalog}
          filters={draft.filters}
          onSave={(filters) => {
            edit({ ...draft, filters })
            setState(initialState({ ...draft, filters }))
          }}
          onClose={() => setDialog(null)}
        />
      )}
      {(dialog?.kind === 'new' || dialog?.kind === 'edit') && draft && catalog && (
        <WidgetDialog
          catalog={catalog}
          initial={dialog.kind === 'edit' ? dialog.widget : null}
          id={dialog.kind === 'edit' ? dialog.widget.id : newWidgetId(draft.widgets)}
          onSave={(w) => {
            edit({ ...draft, widgets: replaceWidget(draft.widgets, w) })
            setDialog(null)
          }}
          onClose={() => setDialog(null)}
        />
      )}
    </div>
  )
}

/** A widget that is only in the local edit state has no stored query to load data for. */
function isNew(w: Widget, view: DashboardView): boolean {
  const stored = view.draft?.widgets.find((x) => x.id === w.id)
  return !stored || JSON.stringify(stored.query ?? null) !== JSON.stringify(w.query ?? null)
}
