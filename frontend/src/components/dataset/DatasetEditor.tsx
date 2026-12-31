import { DeleteDialog } from '../ui'
import { useCallback, useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  actionLabel,
  changed,
  tabOf,
  type DatasetSpec,
  type DatasetView,
  type Issue,
  type Options,
  type Validation,
} from '../../lib/dataset'
import { formatTime, type AuditEntry, type TablePreview } from '../../lib/datasource'
import { ImpactPanel } from '../ImpactPanel'
import { DatasetStatusBadge } from './DatasetsView'
import { FieldsTab } from './FieldsTab'
import { FreshnessTab } from './FreshnessTab'
import { MetricsTab } from './MetricsTab'
import { ModelTab } from './ModelTab'
import { PublishDialog } from './PublishDialog'
import { PublishedAudit } from './RelationAuditPanel'

type Tab = 'model' | 'fields' | 'metrics' | 'freshness' | 'impact' | 'preview' | 'activity'

const TABS: [Tab, string][] = [
  ['model', '表关系'],
  ['fields', '字段'],
  ['metrics', '指标'],
  ['freshness', '数据更新'],
  ['impact', '影响分析'],
  ['preview', '数据预览'],
  ['activity', '操作记录'],
]

/** Everything the tabs need to read and change the draft. */
export interface EditorContext {
  datasetKey: string
  draft: DatasetSpec
  setDraft: (next: DatasetSpec) => void
  readOnly: boolean
  options: Options
  view: DatasetView
  issues: Issue[]
}

export function DatasetEditor({
  datasetKey,
  options,
  onBack,
  onPublished,
  onAsk,
}: {
  datasetKey: string
  options: Options
  onBack: () => void
  onPublished: () => void
  onAsk: (question: string) => void
}) {
  const [view, setView] = useState<DatasetView | null>(null)
  const [draft, setDraft] = useState<DatasetSpec | null>(null)
  const [tab, setTab] = useState<Tab>('model')
  const [issues, setIssues] = useState<Issue[]>([])
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [publishing, setPublishing] = useState<{ validation: Validation; done: boolean } | null>(
    null,
  )
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [canAudit, setCanAudit] = useState(false)
  useEffect(() => {
    let active = true
    api.me().then(
      (me) => {
        if (active) setCanAudit(me.roles.includes('admin') && me.clearance >= 3)
      },
      () => {
        if (active) setCanAudit(false)
      },
    )
    return () => {
      active = false
    }
  }, [])

  const load = useCallback(() => {
    api.datasets.get(datasetKey).then(
      (v) => {
        setView(v)
        setDraft(v.draft)
      },
      (e: Error) => setNotice({ ok: false, text: e.message }),
    )
  }, [datasetKey])
  useEffect(load, [load])

  if (!view || !draft) {
    return notice ? (
      <p role="alert" className="error">
        {notice.text}
      </p>
    ) : (
      <p role="status">加载中…</p>
    )
  }
  const dirty = changed(draft, view.draft)

  const run = async <T,>(label: string, work: () => Promise<T>): Promise<T | null> => {
    setBusy(label)
    setNotice(null)
    try {
      return await work()
    } catch (e) {
      if (e instanceof ApiError && e.code === 'CONFLICT') {
        setNotice({ ok: false, text: '数据集已被他人修改，请刷新后重新编辑（你的修改尚未保存）。' })
      } else if (e instanceof ApiError && Array.isArray(e.details.issues)) {
        setIssues(e.details.issues as Issue[])
        setNotice({ ok: false, text: e.message })
      } else {
        setNotice({ ok: false, text: e instanceof Error ? e.message : String(e) })
      }
      return null
    } finally {
      setBusy(null)
    }
  }

  const save = async (): Promise<DatasetView | null> => {
    const saved = await run('save', () => api.datasets.save(datasetKey, view.version, draft))
    if (saved) {
      setView(saved)
      setDraft(saved.draft)
      setNotice({ ok: true, text: '草稿已保存。发布后才会影响问数和指标目录。' })
    }
    return saved
  }

  const startPublish = async () => {
    const current = dirty ? await save() : view
    if (!current) return
    const v = await run('validate', () => api.datasets.validate(datasetKey))
    if (!v) return
    setIssues(v.issues)
    setPublishing({ validation: v, done: false })
  }

  const publish = async (full: boolean) => {
    const r = await run('publish', () => api.datasets.publish(datasetKey, view.version, full))
    if (!r) {
      setPublishing(null)
      return
    }
    setView(r.dataset)
    setDraft(r.dataset.draft)
    setIssues([])
    setPublishing({ validation: r.validation, done: true })
    onPublished()
  }

  const remove = async () => {
    const ok = await run('delete', async () => {
      await api.datasets.remove(datasetKey)
      return true
    })
    if (ok) onBack()
  }

  const ctx: EditorContext = {
    datasetKey,
    draft,
    setDraft: (next) => {
      setDraft(next)
      // 分段改过后，上次检查的结果已经过时。
      if (next.segments !== draft.segments) {
        setIssues((list) => list.filter((i) => i.target !== 'segments'))
      }
    },
    readOnly: view.readOnly,
    options,
    view,
    issues,
  }
  const counts = (t: Tab) => issues.filter((i) => i.level === 'error' && tabOf(i) === t).length
  return (
    <>
      <button type="button" className="link back" onClick={onBack}>
        ← 数据集
      </button>
      <div className="page-head">
        <div>
          <h2>
            {draft.name} <DatasetStatusBadge status={view.status} />
            {dirty && <span className="badge warn-badge">有未保存修改</span>}
          </h2>
          <p className="muted">
            <span className="mono">{draft.key}</span> · 数据源{' '}
            <span className="mono">{draft.dataSource}</span> · 主表{' '}
            <span className="mono">{draft.base.sql ? '自定义 SQL' : draft.base.table}</span>
            {view.publishedVersion > 0 &&
              ` · 已发布第 ${view.publishedVersion} 版（${formatTime(view.publishedAt)}，${view.publishedBy ?? ''}）`}
          </p>
        </div>
        <div className="actions">
          {!view.readOnly && (
            <>
              <button type="button" disabled={!dirty || busy !== null} onClick={() => void save()}>
                {busy === 'save' ? '保存中…' : '保存草稿'}
              </button>
              <button
                type="button"
                className="primary"
                disabled={busy !== null}
                onClick={() => void startPublish()}
              >
                {busy === 'validate' ? '检查中…' : '发布'}
              </button>
              <button
                type="button"
                className="danger"
                disabled={busy !== null}
                aria-haspopup="dialog"
                onClick={() => setConfirmDelete(true)}
              >
                删除
              </button>
            </>
          )}
        </div>
      </div>
      {view.readOnly && (
        <p className="note">
          这个数据集由代码仓库中的语义模型文件管理，界面上只能查看。修改请提交到语义模型仓库并走评审。
        </p>
      )}
      {view.lastError && (
        <p role="alert" className="notice bad">
          上次加载已发布版本失败：{view.lastError}。修正后重新发布即可恢复。
        </p>
      )}
      {confirmDelete && (
        <DeleteDialog
          title="删除数据集"
          name={view.draft.name}
          onClose={() => setConfirmDelete(false)}
          onConfirm={remove}
        >
          {view.publishedVersion > 0
            ? '已发布的指标和维度将一并移除，不可撤销。如有其他数据集或口径引用，无法删除。'
            : '数据集草稿将被删除，不可撤销。'}
        </DeleteDialog>
      )}
      {notice && (
        <div
          role={notice.ok ? 'status' : 'alert'}
          className={notice.ok ? 'notice ok' : 'notice bad'}
        >
          <strong>{notice.text}</strong>
        </div>
      )}
      <div role="tablist" aria-label="数据集编辑" className="tabs">
        {TABS.map(([k, label]) => (
          <button
            type="button"
            role="tab"
            key={k}
            id={`dm-tab-${k}`}
            aria-selected={tab === k}
            aria-controls={`dm-panel-${k}`}
            onClick={() => setTab(k)}
          >
            {label}
            {k === 'fields' && ` (${draft.fields.length})`}
            {k === 'metrics' && ` (${draft.metrics.length})`}
            {k !== 'preview' && k !== 'activity' && counts(k) > 0 && (
              <span className="badge status-failed" aria-label={`${counts(k)} 个问题`}>
                {counts(k)}
              </span>
            )}
          </button>
        ))}
      </div>
      <section role="tabpanel" id={`dm-panel-${tab}`} aria-labelledby={`dm-tab-${tab}`}>
        {tab === 'model' && <ModelTab ctx={ctx} />}
        {tab === 'model' && canAudit && !view.readOnly && view.publishedVersion > 0 && (
          <PublishedAudit
            key={datasetKey + ':' + view.version}
            datasetKey={datasetKey}
            version={view.version}
            revision={view.publishedVersion}
          />
        )}
        {tab === 'fields' && <FieldsTab ctx={ctx} />}
        {tab === 'metrics' && <MetricsTab ctx={ctx} />}
        {tab === 'freshness' && <FreshnessTab ctx={ctx} />}
        {tab === 'impact' && <DatasetImpact key={view.version} view={view} dirty={dirty} />}
        {tab === 'preview' && <PreviewTab ctx={ctx} />}
        {tab === 'activity' && <ActivityTab datasetKey={datasetKey} revision={view.version} />}
      </section>
      {publishing && (
        <PublishDialog
          key={datasetKey + ':' + view.version}
          canAudit={canAudit && view.draft.joins.some((j) => !!j.evidence)}
          datasetKey={datasetKey}
          version={view.version}
          validation={publishing.validation}
          published={publishing.done}
          busy={busy === 'publish'}
          onPublish={(full) => void publish(full)}
          onClose={() => setPublishing(null)}
          onGoto={(issue) => {
            setTab(tabOf(issue))
            setPublishing(null)
          }}
          onAsk={onAsk}
        />
      )}
    </>
  )
}

function DatasetImpact({ view, dirty }: { view: DatasetView; dirty: boolean }) {
  const published = view.readOnly || view.publishedVersion > 0
  const [draft, setDraft] = useState(!published)
  const version = draft ? view.version : 0
  return (
    <div className="bi-dataset-impact">
      {published && !view.readOnly && (
        <div role="group" aria-label="分析范围" className="bi-impact-switch">
          <button type="button" aria-pressed={!draft} onClick={() => setDraft(false)}>
            当前引用
          </button>
          <button type="button" aria-pressed={draft} onClick={() => setDraft(true)}>
            草稿变更
          </button>
        </div>
      )}
      <p className="muted">
        {draft ? '仅检查已保存草稿相对已发布版本的变更。' : '显示当前已发布数据集的下游引用。'}
        {dirty && '本次分析不包含未保存的修改。'}
      </p>
      <ImpactPanel
        key={version}
        target={{ type: 'dataset', key: view.draft.key, version }}
        overview
      />
    </div>
  )
}

function PreviewTab({ ctx }: { ctx: EditorContext }) {
  const [preview, setPreview] = useState<TablePreview | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [loading, setLoading] = useState(false)
  const load = () => {
    setLoading(true)
    setError(null)
    api.datasets
      .preview(ctx.datasetKey, ctx.draft)
      .then(setPreview, (e: Error) => setError(e.message))
      .finally(() => setLoading(false))
  }
  const names = new Map(ctx.draft.fields.map((f) => [f.key, f.name]))
  return (
    <div className="dm-preview">
      <p className="muted">
        按当前草稿（含未保存的修改）的关联与字段读取样例数据；隐藏字段不显示，敏感字段按你的数据权限脱敏，行级权限同样生效。
      </p>
      <button type="button" disabled={loading} onClick={load}>
        {loading ? '读取中…' : preview ? '刷新预览' : '预览数据'}
      </button>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {preview && preview.masked.length > 0 && (
        <p className="note">
          已脱敏：{preview.masked.map((m) => names.get(m) ?? m).join('、')}（密级高于你的数据权限）
        </p>
      )}
      {preview && (
        <div className="scroll">
          <table aria-label="数据预览" className="grid preview">
            <thead>
              <tr>
                {preview.columns.map((c) => (
                  <th scope="col" key={c}>
                    {names.get(c) ?? c}
                    <div className="muted mono">{c}</div>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {preview.rows.map((r, i) => (
                <tr key={i}>
                  {r.map((v, j) => (
                    <td key={j}>{v === null ? '—' : String(v)}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}

function ActivityTab({ datasetKey, revision }: { datasetKey: string; revision: number }) {
  const [entries, setEntries] = useState<AuditEntry[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.datasets.activity(datasetKey).then(setEntries, (e: Error) => setError(e.message))
  }, [datasetKey, revision])
  if (error) return <p role="alert">{error}</p>
  if (!entries) return <p role="status">加载中…</p>
  if (entries.length === 0) return <p className="empty">还没有操作记录。</p>
  return (
    <table aria-label="操作记录" className="grid">
      <thead>
        <tr>
          <th scope="col">时间</th>
          <th scope="col">操作人</th>
          <th scope="col">操作</th>
          <th scope="col">结果</th>
        </tr>
      </thead>
      <tbody>
        {entries.map((e, i) => (
          <tr key={i}>
            <td>{formatTime(e.at)}</td>
            <td>{e.user}</td>
            <td>{actionLabel(e.action)}</td>
            <td>{e.outcome === 'ok' ? '成功' : e.outcome}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
