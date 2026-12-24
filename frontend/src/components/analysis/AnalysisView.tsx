import { Alert, Button, Spinner } from '@heroui/react'
import { LineChart, Plus, Search, Share2, Trash2 } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  blankLayout,
  summary,
  type AnalysisLayout,
  type AnalysisSummary,
  type FieldPanel,
  type OpenedAnalysis,
} from '../../lib/analysis'
import { shortTime } from '../../lib/conversation'
import type { SemanticQuery } from '../../lib/dashboard'
import { EmptyState, PageHeader, PageShell, StatusChip } from '../ui'
import { AnalysisWorkbench } from './AnalysisWorkbench'

interface Open {
  /** Distinguishes workbench sessions so each starts fresh. */
  seq: number
  opened: OpenedAnalysis | null
  layout: AnalysisLayout
  dropped: string[]
  originQuery?: SemanticQuery | null
}

/** 分析: my and shared analyses, and the workbench for a new, saved or answered one. */
export function AnalysisView({
  fromQuery,
  canSave,
  onOpenDashboard,
}: {
  /** An answer's query to open in the workbench first (在分析中打开). */
  fromQuery?: SemanticQuery | null
  canSave: boolean
  onOpenDashboard: (id: string) => void
}) {
  const [fields, setFields] = useState<FieldPanel | null>(null)
  const [scope, setScope] = useState<'mine' | 'shared'>(canSave ? 'mine' : 'shared')
  const [rows, setRows] = useState<AnalysisSummary[] | null>(null)
  const [q, setQ] = useState('')
  const [open, setOpen] = useState<Open | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)
  const [confirm, setConfirm] = useState<AnalysisSummary | null>(null)
  const sessions = useRef(0)
  const next = () => (sessions.current += 1)

  useEffect(() => {
    api.analysis.fields().then(setFields, (e: Error) => setError(e.message))
  }, [])
  useEffect(() => {
    if (!fromQuery) return
    api.analysis.fromQuery(fromQuery).then(
      (r) =>
        setOpen({
          seq: next(),
          opened: null,
          layout: r.layout,
          dropped: r.dropped,
          originQuery: fromQuery,
        }),
      (e: Error) => setError(e.message),
    )
  }, [fromQuery])
  useEffect(() => {
    if (open) return
    api.analysis.list(scope).then(setRows, (e: Error) => setError(e.message))
  }, [scope, open, revision])

  const openSaved = async (id: string) => {
    setError(null)
    try {
      const a = await api.analysis.get(id)
      setOpen({ seq: next(), opened: a, layout: a.layout, dropped: a.dropped })
    } catch (e) {
      setError((e as Error).message)
    }
  }
  const act = async (fn: () => Promise<unknown>) => {
    setError(null)
    try {
      await fn()
      setRevision((r) => r + 1)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  if (open && fields) {
    return (
      <PageShell className="datasources analysis">
        <AnalysisWorkbench
          key={open.seq}
          fields={fields}
          opened={open.opened}
          initial={open.layout}
          dropped={open.dropped}
          originQuery={open.originQuery}
          canSave={canSave}
          onBack={() => setOpen(null)}
          onOpenDashboard={onOpenDashboard}
        />
      </PageShell>
    )
  }

  const t = q.trim().toLowerCase()
  const shown = (rows ?? []).filter((r) => !t || r.title.toLowerCase().includes(t))
  return (
    <PageShell className="datasources analysis">
      <PageHeader
        title="分析"
        subtitle={
          <>
            从指标和维度中挑选字段做图做表，不用写
            SQL。数字按你的数据权限计算；共享的分析，其他人打开时按各自的权限计算。
            {!canSave && ' 你可以使用分析台和打开共享的分析，但不能保存。'}
          </>
        }
        actions={
          <Button
            type="button"
            variant="primary"
            size="sm"
            aria-label="+ 新建分析"
            className="primary gap-1.5"
            isDisabled={!fields}
            onPress={() =>
              setOpen({ seq: next(), opened: null, layout: blankLayout(), dropped: [] })
            }
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>新建分析</span>
          </Button>
        }
      />

      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div
          className="tabs inline-flex items-center gap-1 rounded-xl bg-surface-secondary p-1"
          role="tablist"
          aria-label="分析范围"
        >
          {canSave && (
            <button
              type="button"
              role="tab"
              aria-selected={scope === 'mine'}
              onClick={() => {
                setRows(null)
                setScope('mine')
              }}
              className={`cursor-pointer rounded-lg border-0 px-3.5 py-1.5 text-xs transition-all ${
                scope === 'mine'
                  ? 'bg-surface font-semibold text-foreground shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              我的分析
            </button>
          )}
          <button
            type="button"
            role="tab"
            aria-selected={scope === 'shared'}
            onClick={() => {
              setRows(null)
              setScope('shared')
            }}
            className={`cursor-pointer rounded-lg border-0 px-3.5 py-1.5 text-xs transition-all ${
              scope === 'shared'
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            共享给我的
          </button>
        </div>

        <div className="filters relative min-w-[220px] flex-1 sm:max-w-xs">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索分析"
            placeholder="搜索标题…"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            className="bi-input w-full py-1.5 pr-3 pl-9"
          />
        </div>
      </div>

      {error && (
        <Alert status="danger" className="error mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}

      {confirm && (
        <div
          className="confirm mb-4 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-danger/35 bg-danger-soft/60 p-4 text-sm"
          role="alertdialog"
          aria-label="确认删除"
        >
          <p className="m-0 text-foreground">
            删除「{confirm.title}」？删除后不能恢复{confirm.shared && '，其他人也将无法打开'}。
          </p>
          <div className="flex items-center gap-2">
            <Button type="button" variant="ghost" size="sm" onPress={() => setConfirm(null)}>
              取消
            </Button>
            <Button
              type="button"
              variant="danger"
              size="sm"
              className="danger"
              onPress={() => {
                const id = confirm.id
                setConfirm(null)
                void act(() => api.analysis.remove(id))
              }}
            >
              删除
            </Button>
          </div>
        </div>
      )}

      {rows === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}

      {rows && shown.length === 0 && (
        <EmptyState
          icon={<LineChart className="h-5 w-5" aria-hidden="true" />}
          title={
            scope === 'mine' ? '还没有保存的分析，点击「新建分析」开始。' : '还没有人共享分析。'
          }
        />
      )}

      {shown.length > 0 && (
        <div className="bi-table-wrap">
          <table aria-label={scope === 'mine' ? '我的分析' : '共享给我的分析'} className="grid">
            <thead>
              <tr>
                <th scope="col">标题</th>
                <th scope="col">内容</th>
                <th scope="col">{scope === 'mine' ? '共享' : '创建人'}</th>
                <th scope="col">最近修改</th>
                {scope === 'mine' && <th scope="col">操作</th>}
              </tr>
            </thead>
            <tbody>
              {shown.map((a) => (
                <tr key={a.id}>
                  <td>
                    <button
                      type="button"
                      className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                      onClick={() => void openSaved(a.id)}
                    >
                      {a.title}
                    </button>
                    {a.description && (
                      <div className="muted small mt-0.5 text-xs text-muted">{a.description}</div>
                    )}
                  </td>
                  <td className="text-xs text-muted">{summary(fields, a.layout)}</td>
                  <td>
                    {scope === 'mine' ? (
                      <StatusChip color={a.shared ? 'accent' : 'default'}>
                        {a.shared ? '是' : '否'}
                      </StatusChip>
                    ) : (
                      <span className="text-sm text-muted">{a.owner}</span>
                    )}
                  </td>
                  <td className="bi-num text-xs text-muted">{shortTime(a.updatedAt)}</td>
                  {scope === 'mine' && (
                    <td>
                      <div className="row-actions gap-1.5">
                        <Button
                          type="button"
                          variant="secondary"
                          size="sm"
                          className="gap-1"
                          onPress={() => void act(() => api.analysis.share(a.id, !a.shared))}
                        >
                          <Share2 className="h-3 w-3" aria-hidden="true" />
                          <span>{a.shared ? '取消共享' : '共享'}</span>
                        </Button>
                        <Button
                          type="button"
                          variant="danger-soft"
                          size="sm"
                          className="danger gap-1"
                          onPress={() => setConfirm(a)}
                        >
                          <Trash2 className="h-3 w-3" aria-hidden="true" />
                          <span>删除</span>
                        </Button>
                      </div>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </PageShell>
  )
}
