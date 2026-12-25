import { ErrorBoundary } from '../ErrorBoundary'
import { LineageButton } from '../LineageCenter'
import { Alert, Button, Spinner } from '@heroui/react'
import {
  ArrowLeft,
  ArrowRight,
  BellPlus,
  ChevronDown,
  Copy,
  Download,
  FileSpreadsheet,
  History,
  Link2,
  Maximize2,
  Minimize2,
  Pencil,
  Plus,
  Printer,
  RefreshCw,
  Save,
  Send,
  SlidersHorizontal,
  Trash2,
  Undo2,
} from 'lucide-react'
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
  restoredNotice,
  stateFor,
  toggleLinkage,
  visibleSpec,
  type DashboardSpec,
  type DashboardView,
  type FilterState,
  type Height,
  type Visibility,
  type Widget,
  type DataView,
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
import type { DataFreshness } from '../../lib/freshness'
import { alertFromWidget, newSubscription } from '../../lib/monitor'
import { arrivalAt, contextOf, type Arrival } from '../../lib/dashboardJump'
import type { Catalog } from '../../lib/types'
import { AlertDialog } from '../monitor/AlertDialog'
import { SubscribeDialog } from '../monitor/SubscribeDialog'
import { BiSelect, EmptyState, StatusChip } from '../ui'
import { FilterBar } from './FilterBar'
import { FilterDialog } from './FilterDialog'
import { CanvasHandle } from './CanvasHandle'
import { DashboardHistory } from './DashboardHistory'
import { arrange, autoLayout, pageOf, sizeRows } from '../../lib/canvas'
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
  initialNotice = null,
  cameFrom = null,
  onJump,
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
  /** What a jump from another dashboard brought along. */
  initialNotice?: { ok: boolean; text: string } | null
  /** The dashboard the viewer jumped from, and how to go back to it. */
  cameFrom?: { title: string; back: () => void } | null
  /** Opens another dashboard, remembering this one's title and view. */
  onJump: (to: Arrival, from: { title: string; view: string }) => void
}) {
  const [view, setView] = useState<DashboardView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState(initialNotice)
  const [page, setPage] = useState('首页')
  const [preview, setPreview] = useState<Widget[] | null>(null)
  const [editing, setEditing] = useState(false)
  const [history, setHistory] = useState(false)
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
  const exportRef = useRef<HTMLDivElement>(null)
  const pendingView = useRef(initialView)
  const viewed = view && !editing ? visibleSpec(view) : null
  const auto = useAutoReload(viewed?.autoRefresh ?? 0)
  const presentation = usePresentation(pageRef)
  const [rotation, setRotation] = useState(0)
  useEffect(() => {
    if (!presentation.presenting || !rotation || !view?.published) return
    const names = [...new Set(view.published.widgets.map(pageOf))]
    if (names.length < 2) return
    const timer = window.setInterval(() => {
      if (!document.hidden)
        setPage((p) => names[(Math.max(0, names.indexOf(p)) + 1) % names.length] ?? '首页')
    }, rotation * 1000)
    return () => window.clearInterval(timer)
  }, [presentation.presenting, rotation, view])
  const onFreshness = useCallback(
    (widget: string, list: DataFreshness[]) => setFreshness((f) => ({ ...f, [widget]: list })),
    [],
  )

  useEffect(() => {
    if (!exportMenu) return
    const close = (e: MouseEvent) => {
      if (exportRef.current && !exportRef.current.contains(e.target as Node)) setExportMenu(false)
    }
    document.addEventListener('mousedown', close)
    return () => document.removeEventListener('mousedown', close)
  }, [exportMenu])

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
      <div className="flex flex-col gap-4">
        <Button
          type="button"
          variant="ghost"
          size="sm"
          aria-label="← 看板"
          className="back w-fit gap-1.5 text-muted"
          onPress={onBack}
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          <span>看板</span>
        </Button>
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      </div>
    )
  }
  if (!view) {
    return (
      <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
        <Spinner size="sm" />
        <span>加载中…</span>
      </p>
    )
  }

  if (history) {
    return (
      <DashboardHistory
        view={view}
        catalog={catalog}
        onAsk={onAsk}
        onBack={() => setHistory(false)}
        onConflict={() => void load(true)}
        onRestored={(v, from) => {
          setView(v)
          setDraft(v.draft ?? null)
          setVisibility(v.visibility)
          setDirty(false)
          if (v.draft) setState(initialState(v.draft))
          setNotice(restoredNotice(from))
          setHistory(false)
          setEditing(true)
        }}
      />
    )
  }

  const shown = editing ? draft : visibleSpec(view)
  const edit = (next: DashboardSpec) => {
    setPreview(null)
    let widgets = next.widgets
    for (const name of new Set(widgets.filter((w) => w.layout.box).map(pageOf)))
      widgets = arrange(widgets, name)
    setDraft({ ...next, widgets })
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

  const all = shown?.widgets ?? []
  const pages = [...new Set(all.map(pageOf))]
  const active = pages.includes(page) ? page : (pages[0] ?? '首页')
  const widgets = (editing && preview ? preview : all).filter((w) => pageOf(w) === active)
  const free = widgets.some((w) => w.layout.box)
  const dataWidgets = widgets.filter((w) => w.kind !== 'text')
  const summary =
    !editing && dataWidgets.length > 0 && dataWidgets.every((w) => freshness[w.id])
      ? freshnessSummary(dataWidgets.map((w) => freshness[w.id] ?? []))
      : null
  const autoLabel = autoRefreshLabel(viewed?.autoRefresh)
  const presenting = presentation.presenting
  // What the server holds for the version being shown; requests may only use its filters.
  const stored = editing ? (view.draft ?? null) : visibleSpec(view)

  /** The dashboard a widget leads to, for viewers who can open it. */
  const jumpOf = (w: Widget) => {
    const to = w.jump?.dashboard
    const target = to ? view.jumps?.[to] : undefined
    if (editing || !viewed || !to || !target) return undefined
    return {
      title: target.title,
      open: (data: DataView, picked: { dimension: string; value: string } | null) => {
        const context = contextOf(w, viewed, stateFor(state, viewed), data, picked)
        onJump(arrivalAt(to, target, viewed.title, context, catalog), {
          title: viewed.title,
          view: viewParam ?? '',
        })
      },
    }
  }

  const lineageTarget = view.published
    ? { kind: 'dashboard', key: id, version: view.publishedVersion }
    : { kind: 'draft', key: id, version: view.version }
  const toolbar = (w: Widget, i: number) => {
    if (!editing || !draft) return undefined
    const idx = draft.widgets.findIndex((x) => x.id === w.id)
    const place = (box: import('../../lib/canvas').Rect, commit: boolean) => {
      const next = arrange(draft.widgets, active, w.id, box)
      if (commit) edit({ ...draft, widgets: next })
      else setPreview(next)
    }
    const setLayout = (patch: Partial<Widget['layout']>) =>
      edit({
        ...draft,
        widgets: replaceWidget(draft.widgets, {
          ...w,
          layout: {
            ...w.layout,
            ...patch,
            ...(w.layout.box && patch.h
              ? { box: { ...w.layout.box, rows: sizeRows[patch.h] } }
              : {}),
          },
        }),
      })
    const reorder = (step: number) => {
      const moved = moveWidget(widgets, i, step)
      let cursor = 0
      return draft.widgets.map((x) => (pageOf(x) === active ? (moved[cursor++] ?? x) : x))
    }
    const name = w.title || '组件'
    return (
      <div
        className="widget-tools mb-2.5 flex flex-wrap items-center gap-1.5 rounded-xl border border-separator bg-surface-secondary/70 p-1.5 text-xs"
        role="group"
        aria-label={`${name}的布局`}
      >
        <BiSelect
          size="sm"
          aria-label={`${name}的宽度`}
          value={w.layout.w}
          onChange={(e) => setLayout({ w: Number(e.target.value) })}
        >
          {(free
            ? Array.from({ length: 10 }, (_, k) => ({ w: k + 3, label: k + 3 + ' 列' }))
            : WIDTHS
          ).map((x) => (
            <option key={x.w} value={x.w}>
              宽 {x.label}
            </option>
          ))}
        </BiSelect>
        <BiSelect
          size="sm"
          aria-label={`${name}的高度`}
          value={w.layout.h}
          onChange={(e) => setLayout({ h: e.target.value as Height })}
        >
          {HEIGHTS.map((x) => (
            <option key={x.h} value={x.h}>
              高 {x.label}
            </option>
          ))}
        </BiSelect>
        {free && (
          <>
            <CanvasHandle widget={w} place={place} />
            <CanvasHandle widget={w} resize place={place} />
            <span className="bi-num text-muted">{w.layout.box?.rows} 行</span>
          </>
        )}
        <button
          type="button"
          disabled={free || i === 0}
          aria-label={`前移${name}`}
          onClick={() => edit({ ...draft, widgets: reorder(-1) })}
          className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border border-border bg-surface text-muted hover:bg-surface-tertiary hover:text-foreground disabled:cursor-not-allowed disabled:opacity-40"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
        <button
          type="button"
          disabled={free || i === widgets.length - 1}
          aria-label={`后移${name}`}
          onClick={() => edit({ ...draft, widgets: reorder(1) })}
          className="inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border border-border bg-surface text-muted hover:bg-surface-tertiary hover:text-foreground disabled:cursor-not-allowed disabled:opacity-40"
        >
          <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
        <button
          type="button"
          onClick={() => setDialog({ kind: 'edit', widget: w })}
          className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2 text-xs font-medium text-foreground hover:bg-surface-tertiary"
        >
          <Pencil className="h-3 w-3 text-muted" aria-hidden="true" />
          <span>编辑</span>
        </button>
        <button
          type="button"
          disabled={draft.widgets.length >= 30}
          onClick={() => edit({ ...draft, widgets: copyWidget(draft.widgets, idx) })}
          className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2 text-xs font-medium text-foreground hover:bg-surface-tertiary disabled:cursor-not-allowed disabled:opacity-40"
        >
          <Copy className="h-3 w-3 text-muted" aria-hidden="true" />
          <span>复制</span>
        </button>
        <button
          type="button"
          className="danger ml-auto inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-danger/30 bg-surface px-2 text-xs font-medium text-danger hover:bg-danger-soft"
          aria-label={`删除${name}`}
          onClick={() => edit({ ...draft, widgets: draft.widgets.filter((x) => x.id !== w.id) })}
        >
          <Trash2 className="h-3 w-3" aria-hidden="true" />
          <span>删除</span>
        </button>
      </div>
    )
  }

  return (
    <div
      className={`dashboard-page flex flex-col gap-3${
        presenting ? ' presenting fixed inset-0 z-50 overflow-auto bg-background p-6' : ''
      }`}
      ref={pageRef}
    >
      <p className="sr-only" role="status">
        {presenting ? '已进入全屏展示，按 Esc 退出' : ''}
      </p>

      {!presenting && (
        <Button
          type="button"
          variant="ghost"
          size="sm"
          aria-label="← 看板"
          className="back -ml-2 w-fit gap-1.5 text-xs text-muted hover:text-foreground"
          onPress={editing ? leaveEdit : onBack}
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          <span>看板</span>
        </Button>
      )}

      {cameFrom && !editing && !presenting && (
        <Button
          type="button"
          variant="secondary"
          size="sm"
          className="w-fit gap-1.5"
          onPress={cameFrom.back}
        >
          <Undo2 className="h-3.5 w-3.5" aria-hidden="true" />
          <span>返回「{cameFrom.title}」</span>
        </Button>
      )}

      <div className="page-head flex flex-wrap items-center gap-2.5 border-b border-separator pb-3.5">
        <h2 className="m-0 text-xl font-semibold tracking-tight text-foreground">
          {shown?.title ?? '看板'}
        </h2>
        <StatusChip
          color={view.status === 'PUBLISHED' ? 'success' : 'warning'}
          className={`db-${view.status.toLowerCase()}`}
        >
          {STATUS_LABEL[view.status]}
        </StatusChip>
        <StatusChip color={view.visibility === 'TENANT' ? 'accent' : 'default'}>
          {VISIBILITY_LABEL[view.visibility]}
        </StatusChip>

        <div className="head-actions ml-auto flex flex-wrap items-center gap-2">
          {!editing && shown && (
            <LineageButton name={shown.title} label="看板血缘" target={lineageTarget} />
          )}
          {!editing && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => {
                setRefresh((r) => r + 1)
                auto.touch()
              }}
            >
              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>刷新</span>
            </Button>
          )}
          {!editing && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              aria-pressed={presenting}
              className="gap-1.5"
              onPress={presenting ? presentation.exit : presentation.enter}
            >
              {presenting ? (
                <Minimize2 className="h-3.5 w-3.5" aria-hidden="true" />
              ) : (
                <Maximize2 className="h-3.5 w-3.5" aria-hidden="true" />
              )}
              <span>{presenting ? '退出全屏' : '全屏'}</span>
            </Button>
          )}
          {!editing && !presenting && view.published && (
            <div ref={exportRef} className="export-menu relative">
              <Button
                type="button"
                variant="secondary"
                size="sm"
                aria-expanded={exportMenu}
                isDisabled={exporting}
                className="gap-1.5"
                onPress={() => setExportMenu((m) => !m)}
              >
                <Download className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{exporting ? '导出中…' : '导出'}</span>
                <ChevronDown className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              </Button>
              {exportMenu && (
                <ul
                  className="menu absolute top-full right-0 z-30 m-0 mt-1.5 flex min-w-[172px] list-none flex-col gap-0.5 rounded-xl border border-border bg-overlay p-1.5 shadow-lg"
                  role="menu"
                  aria-label="导出"
                >
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                      onClick={() => void exportXlsx()}
                    >
                      <FileSpreadsheet className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                      <span>导出 Excel</span>
                    </button>
                  </li>
                  <li role="none">
                    <button
                      type="button"
                      role="menuitem"
                      className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground hover:bg-surface-secondary"
                      onClick={() => {
                        setExportMenu(false)
                        window.print()
                      }}
                    >
                      <Printer className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                      <span>打印 / 另存为 PDF</span>
                    </button>
                  </li>
                </ul>
              )}
            </div>
          )}
          {!editing && !presenting && view.published && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => void copyLink()}
            >
              <Link2 className="h-3.5 w-3.5" aria-hidden="true" />
              <span>复制链接</span>
            </Button>
          )}
          {!editing && !presenting && canSubscribe && view.published && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => setMonitor({ kind: 'subscribe' })}
            >
              <BellPlus className="h-3.5 w-3.5" aria-hidden="true" />
              <span>订阅</span>
            </Button>
          )}
          {!editing && !presenting && view.canEdit && view.published && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              onPress={() => {
                setNotice(null)
                setHistory(true)
              }}
            >
              <History className="h-3.5 w-3.5" aria-hidden="true" />
              <span>版本历史</span>
            </Button>
          )}
          {!editing && !presenting && view.canEdit && (
            <Button
              type="button"
              variant="primary"
              size="sm"
              className="primary gap-1.5"
              onPress={() => {
                setDraft(view.draft ?? null)
                setEditing(true)
                setNotice(null)
              }}
            >
              <Pencil className="h-3.5 w-3.5" aria-hidden="true" />
              <span>编辑</span>
            </Button>
          )}
          {editing && (
            <>
              <Button type="button" variant="ghost" size="sm" onPress={leaveEdit}>
                退出编辑
              </Button>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                className="gap-1.5"
                isDisabled={busy || !dirty}
                onPress={() => void save()}
              >
                <Save className="h-3.5 w-3.5" aria-hidden="true" />
                <span>保存草稿</span>
              </Button>
              <Button
                type="button"
                variant="primary"
                size="sm"
                className="primary gap-1.5"
                isDisabled={busy || (draft?.widgets.length ?? 0) === 0}
                onPress={() => void publish()}
              >
                <Send className="h-3.5 w-3.5" aria-hidden="true" />
                <span>发布</span>
              </Button>
              <Button
                type="button"
                variant="danger-soft"
                size="sm"
                className="danger gap-1.5"
                onPress={() => setConfirmDelete(true)}
              >
                <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                <span>删除</span>
              </Button>
            </>
          )}
        </div>
      </div>

      {!editing && shown?.description && (
        <p className="muted m-0 text-sm text-muted">{shown.description}</p>
      )}

      {!editing && shown && (
        <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
          <p className="db-status muted small bi-num m-0">
            {summary?.through && (
              <span
                className={
                  summary.late.length > 0
                    ? 'freshness late font-medium text-warning-soft-foreground'
                    : 'freshness'
                }
                title={summary.detail}
              >
                数据截至 {summary.through} ·{' '}
              </span>
            )}
            已更新 {clock(auto.updatedAt)}
            {autoLabel && ` · ${autoLabel}`}
            {autoLabel && auto.paused && '（已暂停：页面不在前台）'}
          </p>
          {view.publishedAt && !presenting && (
            <p className="muted small bi-num m-0">
              {view.owner} 创建 · 第 {view.publishedVersion} 版，{view.publishedBy} 于{' '}
              {formatTime(view.publishedAt)} 发布
            </p>
          )}
        </div>
      )}

      {summary && summary.late.length > 0 && (
        <p
          className="notice bad m-0 rounded-xl border border-danger/30 bg-danger-soft px-3.5 py-2 text-xs text-danger-soft-foreground"
          role="status"
        >
          数据延迟：
          {summary.late.map((f) => f.note ?? `${f.name}未按时更新`).join('；')}
        </p>
      )}

      {notice && (
        <p
          className={`notice m-0 rounded-xl border px-3.5 py-2 text-xs ${
            notice.ok
              ? 'ok border-success/30 bg-success-soft text-success-soft-foreground'
              : 'bad border-danger/30 bg-danger-soft text-danger-soft-foreground'
          }`}
          role={notice.ok ? 'status' : 'alert'}
        >
          {notice.text}
        </p>
      )}

      {confirmDelete && (
        <div
          className="confirm flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-danger/35 bg-danger-soft/60 p-4 text-sm"
          role="alertdialog"
          aria-label="确认删除看板"
        >
          <p className="m-0 text-foreground">
            删除后看板、其中的组件和版本历史都无法恢复，已共享给团队的看板也会一并消失。确定删除吗？
          </p>
          <div className="actions flex items-center gap-2">
            <Button type="button" variant="ghost" size="sm" onPress={() => setConfirmDelete(false)}>
              取消
            </Button>
            <Button
              type="button"
              variant="danger"
              size="sm"
              className="danger"
              isDisabled={busy}
              onPress={() => void remove()}
            >
              删除看板
            </Button>
          </div>
        </div>
      )}

      {editing && draft && (
        <div className="dashboard-settings grid gap-4 rounded-2xl border border-border bg-surface p-4 shadow-2xs md:grid-cols-2 lg:grid-cols-4">
          <div className="field flex flex-col gap-1.5">
            <label htmlFor="db-title" className="text-xs font-medium text-foreground">
              名称
            </label>
            <input
              id="db-title"
              value={draft.title}
              maxLength={64}
              onChange={(e) => edit({ ...draft, title: e.target.value })}
            />
          </div>
          <div className="field grow flex flex-col gap-1.5">
            <label htmlFor="db-desc" className="text-xs font-medium text-foreground">
              描述
            </label>
            <input
              id="db-desc"
              value={draft.description}
              maxLength={500}
              onChange={(e) => edit({ ...draft, description: e.target.value })}
            />
          </div>
          <div className="field flex flex-col gap-1.5">
            <label htmlFor="db-auto" className="text-xs font-medium text-foreground">
              自动刷新
            </label>
            <BiSelect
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
            </BiSelect>
            <span id="db-auto-hint" className="muted small text-[11px] leading-snug text-muted">
              查看时按此间隔重新取数；数据没有变化时用缓存，不增加数据源压力。含计算字段的表格每次都会重新查询。
            </span>
          </div>
          <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
            <legend className="mb-1 text-xs font-medium text-foreground">可见范围</legend>
            <div className="flex flex-wrap gap-3 pt-1">
              {(['TENANT', 'PRIVATE'] as Visibility[]).map((v) => (
                <label key={v} className="bi-choice text-sm text-foreground">
                  <input
                    type="radio"
                    name="visibility"
                    checked={visibility === v}
                    onChange={() => {
                      setVisibility(v)
                      setDirty(true)
                    }}
                  />
                  <span>{VISIBILITY_LABEL[v]}</span>
                </label>
              ))}
            </div>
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
              <Button
                type="button"
                variant="secondary"
                size="sm"
                className="gap-1.5"
                onPress={() => setDialog({ kind: 'filters' })}
              >
                <SlidersHorizontal className="h-3.5 w-3.5" aria-hidden="true" />
                <span>设置筛选器</span>
              </Button>
            ) : undefined
          }
        />
      )}

      {(pages.length > 1 || editing) && (
        <div className="my-3 flex flex-wrap items-center gap-2">
          {pages.map((p) => (
            <Button
              key={p}
              size="sm"
              aria-pressed={p === active}
              variant={p === active ? 'primary' : 'ghost'}
              onPress={() => setPage(p)}
            >
              {p}
            </Button>
          ))}
          {presenting && pages.length > 1 && (
            <BiSelect
              aria-label="大屏轮播"
              size="sm"
              value={rotation}
              onChange={(e) => setRotation(Number(e.target.value))}
              wrapperClassName="ml-auto"
            >
              <option value={0}>暂停轮播</option>
              {[10, 30, 60].map((n) => (
                <option key={n} value={n}>
                  每 {n} 秒切换页签
                </option>
              ))}
            </BiSelect>
          )}
          {editing && draft && widgets.length > 0 && (
            <Button
              size="sm"
              variant="secondary"
              className="ml-auto"
              onPress={() =>
                edit({
                  ...draft,
                  widgets: free
                    ? all.map((x) => (pageOf(x) === active ? autoLayout(x) : x))
                    : arrange(all, active),
                })
              }
            >
              {free ? '恢复自动布局' : '自由布局'}
            </Button>
          )}
        </div>
      )}
      {editing && draft && (
        <p className="mb-3 text-xs text-muted">
          {free
            ? '拖动十字移动组件，拖动斜箭头调节尺寸。选中手柄后也可以使用方向键。'
            : '在组件编辑器填写页签名称即可新建页签或移动组件。'}
        </p>
      )}
      {widgets.length === 0 && (
        <EmptyState
          title={
            editing
              ? '看板还没有组件。点击「添加组件」，或在问数里把答案加到这个看板。'
              : '这个看板还没有组件。'
          }
        />
      )}

      {!editing && widgets.length > 1 && (
        <nav aria-label="看板组件导航" className="bi-widget-nav">
          {widgets.map((w, index) => (
            <button
              type="button"
              key={w.id}
              onClick={(e) => {
                const card =
                  e.currentTarget.parentElement?.nextElementSibling?.querySelectorAll<HTMLElement>(
                    '.widget',
                  )[index]
                if (card) {
                  card.tabIndex = -1
                  card.focus({ preventScroll: true })
                  card.scrollIntoView({ block: 'start' })
                }
              }}
            >
              {w.title || '组件 ' + String(index + 1)}
            </button>
          ))}
        </nav>
      )}
      <div className={`dashboard-grid grid grid-cols-12 gap-4 ${free ? 'bi-free-grid' : ''}`}>
        {widgets.map((w, i) => (
          <ErrorBoundary
            key={`${w.id}-${editing ? 'd' : 'p'}`}
            title={`组件「${w.title || '未命名'}」渲染异常`}
            compact
            resetKey={`${w.id}-${editing ? 'd' : 'p'}-${refresh}`}
          >
            <WidgetCard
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
              jump={jumpOf(w)}
              onFreshness={onFreshness}
              onAlert={
                !editing && canSubscribe && catalog && w.kind === 'kpi'
                  ? () => setMonitor({ kind: 'alert', widget: w })
                  : undefined
              }
              toolbar={
                !editing && w.query ? (
                  <div className="flex justify-end">
                    <LineageButton
                      label="图表血缘"
                      name={w.title || '组件'}
                      target={{ ...lineageTarget, widget: w.id }}
                    />
                  </div>
                ) : (
                  toolbar(w, i)
                )
              }
            />
          </ErrorBoundary>
        ))}
      </div>

      {editing && draft && catalog && (
        <div className="actions mt-2 flex items-center gap-3">
          <Button
            type="button"
            variant="secondary"
            size="sm"
            aria-label="+ 添加组件"
            className="gap-1.5"
            isDisabled={draft.widgets.length >= 30}
            onPress={() => setDialog({ kind: 'new' })}
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>添加组件</span>
          </Button>
          {draft.widgets.length >= 30 && (
            <span className="muted text-xs text-muted">一个看板最多 30 个组件</span>
          )}
        </div>
      )}

      {dirty && editing && (
        <p className="muted m-0 text-xs text-muted" role="status">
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
          dashboardId={id}
          initial={dialog.kind === 'edit' ? dialog.widget : null}
          id={dialog.kind === 'edit' ? dialog.widget.id : newWidgetId(draft.widgets)}
          onSave={(w) => {
            const next =
              dialog.kind === 'new' && !w.layout.page && active !== '首页'
                ? { ...w, layout: { ...w.layout, page: active } }
                : w
            setPage(pageOf(next))
            edit({ ...draft, widgets: replaceWidget(draft.widgets, next) })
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
