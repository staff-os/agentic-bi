import { Button, Spinner } from '@heroui/react'
import { ArrowLeft, RotateCcw } from 'lucide-react'
import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import { pageOf } from '../../lib/canvas'
import {
  firstToPreview,
  initialState,
  stateFor,
  toggleLinkage,
  type DashboardView,
  type FilterState,
  type VersionSummary,
  type VersionView,
} from '../../lib/dashboard'
import { withDrill } from '../../lib/dashboardView'
import { formatTime } from '../../lib/datasource'
import type { Catalog } from '../../lib/types'
import { EmptyState, StatusChip } from '../ui'
import { FilterBar } from './FilterBar'
import { WidgetCard } from './WidgetCard'

/** Published versions of a dashboard: preview one, and copy it back into the draft. */
export function DashboardHistory({
  view,
  catalog,
  onAsk,
  onBack,
  onRestored,
  onConflict,
}: {
  view: DashboardView
  catalog: Catalog | null
  onAsk: (question: string) => void
  onBack: () => void
  /** The draft now holds this version; nothing is published yet. */
  onRestored: (next: DashboardView, from: VersionView) => void
  /** Someone else changed the dashboard: load what it is now. */
  onConflict: () => void
}) {
  const id = view.id
  const [versions, setVersions] = useState<VersionSummary[] | null>(null)
  const [selected, setSelected] = useState<number | null>(null)
  const [opened, setOpened] = useState<VersionView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [confirming, setConfirming] = useState(false)
  const [busy, setBusy] = useState(false)

  // The list follows the dashboard: a version published meanwhile shows up after a conflict.
  useEffect(() => {
    let live = true
    api.dashboards.versions(id).then(
      (list) => {
        if (!live) return
        setVersions(list)
        setSelected((n) => n ?? firstToPreview(list))
      },
      (e: Error) => live && setError(e.message),
    )
    return () => {
      live = false
    }
  }, [id, view.version])

  useEffect(() => {
    if (selected === null) return
    let live = true
    api.dashboards.version(id, selected).then(
      (v) => live && setOpened(v),
      (e: Error) => live && setError(e.message),
    )
    return () => {
      live = false
    }
  }, [id, selected])

  const choose = (number: number) => {
    setSelected(number)
    setConfirming(false)
    setError(null)
  }

  const restore = async (from: VersionView) => {
    setBusy(true)
    setError(null)
    try {
      onRestored(await api.dashboards.restore(id, from.number, view.version), from)
    } catch (e) {
      setBusy(false)
      setConfirming(false)
      if (e instanceof ApiError && e.code === 'CONFLICT') {
        setError('看板刚被其他人修改，草稿没有变化。已载入最新内容，请核对后重新恢复。')
        onConflict()
      } else setError((e as Error).message)
    }
  }

  const shown = opened?.number === selected ? opened : null
  // The current version with nothing changed since is already what the draft holds.
  const restorable = shown && !(shown.number === view.publishedVersion && view.status !== 'CHANGED')

  return (
    <div className="dashboard-page dashboard-history flex flex-col gap-3">
      <Button
        type="button"
        variant="ghost"
        size="sm"
        aria-label="← 返回看板"
        className="back -ml-2 w-fit gap-1.5 text-xs text-muted hover:text-foreground"
        onPress={onBack}
      >
        <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
        <span>返回看板</span>
      </Button>
      <div className="page-head flex flex-wrap items-center gap-2.5 border-b border-separator pb-3.5">
        <h2 className="m-0 text-xl font-semibold tracking-tight text-foreground">版本历史</h2>
        <p className="m-0 text-xs text-muted">
          恢复只会改写草稿，重新发布后其他人才能看到。每个看板保留最近 30 版。
        </p>
      </div>

      {error && (
        <p
          className="notice bad m-0 rounded-xl border border-danger/30 bg-danger-soft px-3.5 py-2 text-xs text-danger-soft-foreground"
          role="alert"
        >
          {error}
        </p>
      )}
      {!versions && !error && <Loading />}
      {versions?.length === 0 && <EmptyState title="还没有发布过，发布后这里会保留每一版。" />}

      {versions && versions.length > 0 && (
        <div className="bi-version-layout">
          <ol className="bi-version-list" aria-label="发布版本">
            {versions.map((v) => (
              <li key={v.number}>
                <button
                  type="button"
                  className="bi-version-button"
                  aria-current={v.number === selected ? 'true' : undefined}
                  onClick={() => choose(v.number)}
                >
                  <span className="flex items-center gap-2">
                    <strong className="bi-num">第 {v.number} 版</strong>
                    {v.current && <span className="text-muted">当前发布</span>}
                  </span>
                  <span className="truncate">{v.title}</span>
                  <span className="bi-num text-muted">
                    {v.publishedBy} · {formatTime(v.publishedAt)} · {v.widgets} 个组件
                  </span>
                </button>
              </li>
            ))}
          </ol>

          <section
            className="flex min-w-0 flex-col gap-3"
            aria-label={selected === null ? '版本预览' : `第 ${selected} 版预览`}
          >
            {!shown && !error && <Loading />}
            {shown && (
              <>
                <div className="flex flex-wrap items-center gap-2.5">
                  <h3 className="m-0 text-[15px] font-semibold text-foreground">
                    {shown.content.title}
                  </h3>
                  <StatusChip color="default">第 {shown.number} 版</StatusChip>
                  {restorable && !confirming && (
                    <Button
                      type="button"
                      variant="primary"
                      size="sm"
                      className="primary ml-auto gap-1.5"
                      onPress={() => setConfirming(true)}
                    >
                      <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                      <span>恢复到此版本</span>
                    </Button>
                  )}
                </div>
                {shown.content.description && (
                  <p className="m-0 text-sm text-muted">{shown.content.description}</p>
                )}
                {confirming && (
                  <div
                    className="confirm flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-border bg-surface-secondary p-4 text-sm"
                    role="alertdialog"
                    aria-label="确认恢复版本"
                  >
                    <p className="m-0 text-foreground">
                      把第 {shown.number} 版写入草稿？
                      {view.status === 'CHANGED' && '当前草稿中还没发布的修改会被覆盖，无法找回。'}
                      其他人看到的内容不变，发布后才会生效。
                    </p>
                    <div className="actions flex items-center gap-2">
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        onPress={() => setConfirming(false)}
                      >
                        取消
                      </Button>
                      <Button
                        type="button"
                        variant="primary"
                        size="sm"
                        className="primary"
                        isDisabled={busy}
                        onPress={() => void restore(shown)}
                      >
                        写入草稿
                      </Button>
                    </div>
                  </div>
                )}
                {shown.problems.length > 0 && (
                  <div className="warning m-0" role="note" aria-label="不能直接发布的内容">
                    <p className="m-0">
                      这一版有 {shown.problems.length}{' '}
                      处内容已不能使用。恢复后需要修改或删除，才能发布：
                    </p>
                    <ul className="m-0 mt-1 list-disc pl-5">
                      {shown.problems.map((p) => (
                        <li key={p}>{p}</li>
                      ))}
                    </ul>
                  </div>
                )}
                <VersionPreview
                  key={shown.number}
                  id={id}
                  version={shown}
                  catalog={catalog}
                  onAsk={onAsk}
                />
              </>
            )}
          </section>
        </div>
      )}
    </div>
  )
}

function Loading() {
  return (
    <p role="status" className="m-0 flex items-center gap-2 py-8 text-sm text-muted">
      <Spinner size="sm" />
      <span>加载中…</span>
    </p>
  )
}

/** The old version as its viewers saw it, with data computed now for the person previewing. */
function VersionPreview({
  id,
  version,
  catalog,
  onAsk,
}: {
  id: string
  version: VersionView
  catalog: Catalog | null
  onAsk: (question: string) => void
}) {
  const spec = version.content
  const [state, setState] = useState<FilterState>(() => initialState(spec))
  const pages = [...new Set(spec.widgets.map(pageOf))]
  const [page, setPage] = useState(pages[0] ?? '首页')
  const widgets = spec.widgets.filter((w) => pageOf(w) === page)
  const free = widgets.some((w) => w.layout.box)
  return (
    <>
      <FilterBar
        dashboardId={id}
        spec={spec}
        state={state}
        catalog={catalog}
        rowFiltered={version.rowFiltered}
        onChange={setState}
        onReset={() => setState(initialState(spec))}
      />
      {pages.length > 1 && (
        <div className="flex flex-wrap items-center gap-2" role="group" aria-label="页签">
          {pages.map((p) => (
            <Button
              key={p}
              size="sm"
              aria-pressed={p === page}
              variant={p === page ? 'primary' : 'ghost'}
              onPress={() => setPage(p)}
            >
              {p}
            </Button>
          ))}
        </div>
      )}
      <div className={`dashboard-grid grid grid-cols-12 gap-4 ${free ? 'bi-free-grid' : ''}`}>
        {widgets.map((w) => (
          <WidgetCard
            key={w.id}
            dashboardId={id}
            version={version.number}
            widget={w}
            state={stateFor(state, spec)}
            refresh={0}
            draft={false}
            catalog={catalog}
            onPick={(dim, value) =>
              setState((s) => ({ ...s, linkage: toggleLinkage(s.linkage, dim, value) }))
            }
            onAsk={onAsk}
            onDrill={(path) => setState((s) => ({ ...s, drill: withDrill(s.drill, w.id, path) }))}
          />
        ))}
      </div>
    </>
  )
}
