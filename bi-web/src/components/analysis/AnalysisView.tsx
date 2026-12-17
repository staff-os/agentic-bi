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
import { AnalysisWorkbench } from './AnalysisWorkbench'

interface Open {
  /** Distinguishes workbench sessions so each starts fresh. */
  seq: number
  opened: OpenedAnalysis | null
  layout: AnalysisLayout
  dropped: string[]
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
      (r) => setOpen({ seq: next(), opened: null, layout: r.layout, dropped: r.dropped }),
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
      <main className="datasources analysis">
        <AnalysisWorkbench
          key={open.seq}
          fields={fields}
          opened={open.opened}
          initial={open.layout}
          dropped={open.dropped}
          canSave={canSave}
          onBack={() => setOpen(null)}
          onOpenDashboard={onOpenDashboard}
        />
      </main>
    )
  }
  const t = q.trim().toLowerCase()
  const shown = (rows ?? []).filter((r) => !t || r.title.toLowerCase().includes(t))
  return (
    <main className="datasources analysis">
      <div className="page-head">
        <h2>分析</h2>
        <button
          type="button"
          className="primary"
          disabled={!fields}
          onClick={() => setOpen({ seq: next(), opened: null, layout: blankLayout(), dropped: [] })}
        >
          + 新建分析
        </button>
      </div>
      <p className="muted">
        从指标和维度中挑选字段做图做表，不用写
        SQL。数字按你的数据权限计算；共享的分析，其他人打开时按各自的权限计算。
        {!canSave && ' 你可以使用分析台和打开共享的分析，但不能保存。'}
      </p>
      <div className="tabs" role="tablist" aria-label="分析范围">
        {canSave && (
          <button
            type="button"
            role="tab"
            aria-selected={scope === 'mine'}
            onClick={() => {
              setRows(null)
              setScope('mine')
            }}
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
        >
          共享给我的
        </button>
      </div>
      <div className="filters">
        <input
          type="search"
          aria-label="搜索分析"
          placeholder="搜索标题…"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
      </div>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {confirm && (
        <div className="confirm" role="alertdialog" aria-label="确认删除">
          <p>
            删除「{confirm.title}」？删除后不能恢复{confirm.shared && '，其他人也将无法打开'}。
          </p>
          <button
            type="button"
            className="danger"
            onClick={() => {
              const id = confirm.id
              setConfirm(null)
              void act(() => api.analysis.remove(id))
            }}
          >
            删除
          </button>
          <button type="button" onClick={() => setConfirm(null)}>
            取消
          </button>
        </div>
      )}
      {rows === null && !error && <p role="status">加载中…</p>}
      {rows && shown.length === 0 && (
        <p className="empty">
          {scope === 'mine' ? '还没有保存的分析，点击「新建分析」开始。' : '还没有人共享分析。'}
        </p>
      )}
      {shown.length > 0 && (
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
                  <button type="button" className="link" onClick={() => void openSaved(a.id)}>
                    {a.title}
                  </button>
                  {a.description && <div className="muted small">{a.description}</div>}
                </td>
                <td>{summary(fields, a.layout)}</td>
                <td>{scope === 'mine' ? (a.shared ? '是' : '否') : a.owner}</td>
                <td>{shortTime(a.updatedAt)}</td>
                {scope === 'mine' && (
                  <td className="row-actions">
                    <button
                      type="button"
                      onClick={() => void act(() => api.analysis.share(a.id, !a.shared))}
                    >
                      {a.shared ? '取消共享' : '共享'}
                    </button>
                    <button type="button" className="danger" onClick={() => setConfirm(a)}>
                      删除
                    </button>
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </main>
  )
}
