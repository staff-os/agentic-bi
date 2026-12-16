import { useCallback, useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  SSL_LABEL,
  actionLabel,
  formatTime,
  syncText,
  type AuditEntry,
  type DataSourceView,
  type TableMeta,
  type TablePreview,
  type TableSummary,
  type TestResult,
  type Usage,
} from '../../lib/datasource'
import { StatusBadge } from './DataSourcesView'
import { SyncSchedule } from './SyncSchedule'

type Tab = 'tables' | 'connection' | 'usage' | 'activity'
const TABS: [Tab, string][] = [
  ['tables', '表与字段'],
  ['connection', '连接信息'],
  ['usage', '引用'],
  ['activity', '操作记录'],
]

interface Props {
  sourceKey: string
  onBack: () => void
  onEdit: (s: DataSourceView) => void
  onDeleted: () => void
  /** Starts a dataset on one of the source's tables. */
  onModel?: (dataSource: string, table: string) => void
}

/** One data source: status and actions, with tables, connection, usage and activity tabs. */
export function DataSourceDetail({ sourceKey, onBack, onEdit, onDeleted, onModel }: Props) {
  const [source, setSource] = useState<DataSourceView | null>(null)
  const [tab, setTab] = useState<Tab>('tables')
  const [busy, setBusy] = useState<'test' | 'sync' | 'delete' | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string; hint?: string } | null>(null)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [revision, setRevision] = useState(0)

  const load = useCallback(() => {
    api.dataSources
      .get(sourceKey)
      .then(setSource, (e: Error) => setNotice({ ok: false, text: e.message }))
  }, [sourceKey])
  useEffect(load, [load, revision])

  const run = async (kind: 'test' | 'sync') => {
    setBusy(kind)
    setNotice(null)
    try {
      if (kind === 'test') {
        const r: TestResult = await api.dataSources.test(sourceKey)
        setNotice(
          r.ok
            ? { ok: true, text: `连接成功 · ${r.product} ${r.version} · ${r.latencyMs} ms` }
            : { ok: false, text: r.title, hint: r.hint },
        )
      } else {
        const s = await api.dataSources.sync(sourceKey)
        setNotice({ ok: true, text: `同步完成：${syncText(s)}` })
      }
      setRevision((n) => n + 1)
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(null)
    }
  }

  const remove = async () => {
    setBusy('delete')
    setNotice(null)
    try {
      await api.dataSources.remove(sourceKey)
      onDeleted()
    } catch (e) {
      const usages = e instanceof ApiError ? (e.details.usages as string[] | undefined) : undefined
      setNotice({
        ok: false,
        text: (e as Error).message,
        hint: usages?.length ? `引用方：${usages.join('、')}` : undefined,
      })
      setConfirmDelete(false)
    } finally {
      setBusy(null)
    }
  }

  return (
    <>
      <button type="button" className="link back" onClick={onBack}>
        ← 返回列表
      </button>
      {!source && !notice && <p role="status">加载中…</p>}
      {source && (
        <>
          <div className="page-head">
            <div>
              <h2>
                {source.name} <StatusBadge status={source.status} />
                {source.builtIn && <span className="badge">内置</span>}
              </h2>
              <p className="muted">
                <span className="mono">{source.key}</span> · {source.typeLabel} ·{' '}
                <span className="mono">{source.address}</span>
              </p>
              {source.description && <p>{source.description}</p>}
            </div>
            <div className="actions">
              <button type="button" disabled={busy !== null} onClick={() => void run('test')}>
                {busy === 'test' ? '测试中…' : '测试连接'}
              </button>
              <button type="button" disabled={busy !== null} onClick={() => void run('sync')}>
                {busy === 'sync' ? '同步中…' : '同步元数据'}
              </button>
              {!source.builtIn && (
                <>
                  <button type="button" disabled={busy !== null} onClick={() => onEdit(source)}>
                    编辑
                  </button>
                  <button
                    type="button"
                    className="danger"
                    disabled={busy !== null}
                    onClick={() => setConfirmDelete(true)}
                  >
                    删除
                  </button>
                </>
              )}
            </div>
          </div>
          {source.builtIn && (
            <p className="note">内置数据源由部署配置管理，只能测试和同步，不能在界面修改或删除。</p>
          )}
          {confirmDelete && (
            <div role="dialog" aria-label="删除数据源" className="confirm">
              <p>
                确定删除数据源「{source.name}」吗？已同步的表结构会一并删除，此操作不可撤销。
                {source.usageCount > 0 &&
                  ` 当前有 ${source.usageCount} 个数据集在使用它，将无法删除。`}
              </p>
              <button
                type="button"
                className="danger"
                disabled={busy !== null}
                onClick={() => void remove()}
              >
                确认删除
              </button>
              <button type="button" onClick={() => setConfirmDelete(false)}>
                取消
              </button>
            </div>
          )}
          {notice && (
            <div
              role={notice.ok ? 'status' : 'alert'}
              className={notice.ok ? 'notice ok' : 'notice bad'}
            >
              <strong>{notice.text}</strong>
              {notice.hint && <span>{notice.hint}</span>}
            </div>
          )}
          <p className="muted">
            上次同步：{syncText(source.lastSync)}
            {source.lastTest && ` · 上次测试：${formatTime(source.lastTest.testedAt)}`}
          </p>
          {!source.builtIn && <SyncSchedule sourceKey={sourceKey} />}
          <div role="tablist" aria-label="数据源详情" className="tabs">
            {TABS.map(([k, label]) => (
              <button
                type="button"
                role="tab"
                key={k}
                id={`ds-tab-${k}`}
                aria-selected={tab === k}
                aria-controls={`ds-panel-${k}`}
                onClick={() => setTab(k)}
              >
                {label}
                {k === 'usage' && ` (${source.usageCount})`}
              </button>
            ))}
          </div>
          <section role="tabpanel" id={`ds-panel-${tab}`} aria-labelledby={`ds-tab-${tab}`}>
            {tab === 'tables' && (
              <TablesTab
                sourceKey={sourceKey}
                revision={revision}
                onModel={
                  onModel && source.status === 'OK' ? (t) => onModel(sourceKey, t) : undefined
                }
              />
            )}
            {tab === 'connection' && <ConnectionTab source={source} />}
            {tab === 'usage' && <UsageTab sourceKey={sourceKey} />}
            {tab === 'activity' && <ActivityTab sourceKey={sourceKey} revision={revision} />}
          </section>
        </>
      )}
      {!source && notice && (
        <p role="alert" className="error">
          {notice.text}
        </p>
      )}
    </>
  )
}

function TablesTab({
  sourceKey,
  revision,
  onModel,
}: {
  sourceKey: string
  revision: number
  onModel?: (table: string) => void
}) {
  const [tables, setTables] = useState<TableSummary[] | null>(null)
  const [q, setQ] = useState('')
  const [selected, setSelected] = useState<TableMeta | null>(null)
  const [preview, setPreview] = useState<TablePreview | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [loadingPreview, setLoadingPreview] = useState(false)

  useEffect(() => {
    api.dataSources.tables(sourceKey).then(setTables, (e: Error) => setError(e.message))
  }, [sourceKey, revision])

  const open = (t: TableSummary) => {
    setPreview(null)
    setError(null)
    api.dataSources
      .table(sourceKey, t.schema, t.name)
      .then(setSelected, (e: Error) => setError(e.message))
  }
  const loadPreview = async (t: TableMeta) => {
    setLoadingPreview(true)
    setError(null)
    try {
      setPreview(await api.dataSources.preview(sourceKey, t.schema, t.name))
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setLoadingPreview(false)
    }
  }

  const needle = q.trim().toLowerCase()
  const shown = (tables ?? []).filter(
    (t) =>
      !needle ||
      t.name.toLowerCase().includes(needle) ||
      (t.remarks ?? '').toLowerCase().includes(needle),
  )
  if (tables?.length === 0) {
    return (
      <p className="empty">
        尚未同步到任何表。请点击「同步元数据」，或检查账号是否有读取表结构的权限。
      </p>
    )
  }
  return (
    <div className="tables-layout">
      <div className="table-list">
        <input
          type="search"
          aria-label="搜索表"
          placeholder="表名或注释"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        {tables === null && <p role="status">加载中…</p>}
        <ul aria-label="表">
          {shown.map((t) => (
            <li key={`${t.schema}.${t.name}`}>
              <button
                type="button"
                aria-current={selected?.name === t.name && selected.schema === t.schema}
                onClick={() => open(t)}
              >
                <span className="mono">{t.name}</span>
                {t.type === 'VIEW' && <span className="badge">视图</span>}
                <span className="muted">
                  {t.schema} · {t.columnCount} 列{t.remarks ? ` · ${t.remarks}` : ''}
                </span>
              </button>
            </li>
          ))}
        </ul>
      </div>
      <div className="table-detail">
        {error && <p role="alert">{error}</p>}
        {!selected && <p className="muted">选择左侧的表查看字段与数据预览。</p>}
        {selected && (
          <>
            <h3>
              <span className="mono">{selected.name}</span>
              {selected.remarks && <span className="muted"> · {selected.remarks}</span>}
            </h3>
            <table aria-label="字段" className="grid">
              <thead>
                <tr>
                  <th scope="col">字段</th>
                  <th scope="col">类型</th>
                  <th scope="col">可空</th>
                  <th scope="col">注释</th>
                </tr>
              </thead>
              <tbody>
                {selected.columns.map((c) => (
                  <tr key={c.name}>
                    <td className="mono">
                      {c.name}
                      {c.primaryKey && <span className="badge">主键</span>}
                    </td>
                    <td className="mono">{c.dataType}</td>
                    <td>{c.nullable ? '是' : '否'}</td>
                    <td>{c.remarks ?? ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <button
              type="button"
              disabled={loadingPreview}
              onClick={() => void loadPreview(selected)}
            >
              {loadingPreview ? '加载中…' : '预览数据'}
            </button>
            {onModel && (
              <button type="button" onClick={() => onModel(selected.name)}>
                新建数据集
              </button>
            )}
            {preview && (
              <div className="preview">
                <p className="muted">
                  前 {preview.rows.length} 行（最多 50 行，预览会记录在操作记录中）
                </p>
                {preview.masked.length > 0 && (
                  <p className="note">
                    已脱敏：{preview.masked.join('、')}（敏感级别高于你的权限，与查询时的规则一致）
                  </p>
                )}
                <div className="scroll">
                  <table aria-label="数据预览" className="grid">
                    <thead>
                      <tr>
                        {preview.columns.map((c) => (
                          <th scope="col" key={c}>
                            {c}
                          </th>
                        ))}
                      </tr>
                    </thead>
                    <tbody>
                      {preview.rows.map((row, i) => (
                        <tr key={i}>
                          {row.map((v, j) => (
                            <td key={j}>
                              {v === null ? <span className="muted">NULL</span> : String(v)}
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            )}
          </>
        )}
      </div>
    </div>
  )
}

function ConnectionTab({ source }: { source: DataSourceView }) {
  const s = source.settings
  const rows: [string, string][] = source.builtIn
    ? [['配置方式', '部署配置（application.yml）']]
    : [
        ['主机', s.host ?? '—'],
        ['端口', s.port == null ? '—' : String(s.port)],
        ['数据库', s.database ?? '—'],
        ['Schema', s.schema ?? '—'],
        ['用户名', s.username ?? '—'],
        ['密码', source.hasPassword ? '已加密保存（不显示）' : '未设置'],
        ['SSL 模式', s.sslMode ? SSL_LABEL[s.sslMode] : '—'],
        ['连接超时', `${s.connectTimeoutSeconds ?? 10} 秒`],
        ['连接池大小', String(s.maxPoolSize ?? 8)],
        [
          '连接参数',
          Object.entries(s.params)
            .map(([k, v]) => `${k}=${v}`)
            .join('，') || '—',
        ],
      ]
  rows.push(
    ['创建', `${source.createdBy} · ${formatTime(source.createdAt)}`],
    ['最近修改', `${source.updatedBy} · ${formatTime(source.updatedAt)}`],
  )
  return (
    <dl className="props">
      {rows.map(([k, v]) => (
        <div key={k}>
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  )
}

function UsageTab({ sourceKey }: { sourceKey: string }) {
  const [usage, setUsage] = useState<Usage[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.dataSources.usage(sourceKey).then(setUsage, (e: Error) => setError(e.message))
  }, [sourceKey])
  if (error) return <p role="alert">{error}</p>
  if (!usage) return <p role="status">加载中…</p>
  if (usage.length === 0) return <p className="empty">暂无数据集引用该数据源，可以安全删除。</p>
  return (
    <ul aria-label="引用的数据集" className="usage">
      {usage.map((u) => (
        <li key={u.key}>
          数据集 <strong>{u.name}</strong> <span className="mono muted">{u.key}</span>
        </li>
      ))}
    </ul>
  )
}

function ActivityTab({ sourceKey, revision }: { sourceKey: string; revision: number }) {
  const [rows, setRows] = useState<AuditEntry[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.dataSources.activity(sourceKey).then(setRows, (e: Error) => setError(e.message))
  }, [sourceKey, revision])
  if (error) return <p role="alert">{error}</p>
  if (!rows) return <p role="status">加载中…</p>
  if (rows.length === 0) return <p className="empty">暂无操作记录。</p>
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
        {rows.map((r, i) => (
          <tr key={i}>
            <td>{formatTime(r.at)}</td>
            <td>{r.user}</td>
            <td>{actionLabel(r.action)}</td>
            <td>{r.outcome === 'ok' ? '成功' : `失败（${r.outcome}）`}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
