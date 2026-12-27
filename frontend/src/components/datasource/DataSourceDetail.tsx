import { Button } from '@heroui/react'
import { LineageButton } from '../LineageCenter'
import { ChevronDown, ChevronRight, Database, Eye, Layers, Table2 } from 'lucide-react'
import { useCallback, useEffect, useMemo, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  SSL_LABEL,
  actionLabel,
  formatTime,
  mergeText,
  refreshResultText,
  refreshScheduleText,
  syncText,
  type AuditEntry,
  type DataSourceView,
  type FileView,
  type SnapshotRefreshView,
  type SyncRunView,
  type TableMeta,
  type TablePreview,
  type TableSummary,
  type TestResult,
  type Usage,
} from '../../lib/datasource'
import {
  buildTableTree,
  initialExpandedGroups,
  tableKey,
  type TableGroupMode,
  type TableTypeFilter,
} from '../../lib/tableTree'
import { HighlightText } from '../dataset/TableTreePicker'
import { StatusBadge } from './DataSourcesView'
import { Field } from '../Field'
import { BiSelect, DeleteDialog } from '../ui'
import { FileHistory } from './FileHistory'
import { FileInput } from './FileInput'
import { SyncResult } from './SyncResult'
import { SyncSchedule } from './SyncSchedule'

const SYNC_POLL_MS = 1500

type Tab = 'tables' | 'connection' | 'files' | 'usage' | 'activity'
const TABS: [Tab, string][] = [
  ['tables', '表与字段'],
  ['connection', '连接信息'],
  ['files', '历史版本'],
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
  const [busy, setBusy] = useState<'test' | 'sync' | 'delete' | 'file' | 'full' | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string; hint?: string } | null>(null)
  const [updateOpen, setUpdateOpen] = useState(false)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [revision, setRevision] = useState(0)
  const [sync, setSync] = useState<SyncRunView | null>(null)
  const [file, setFile] = useState<FileView | null>(null)
  const syncing = sync?.state === 'RUNNING'

  const load = useCallback(() => {
    api.dataSources
      .get(sourceKey)
      .then(setSource, (e: Error) => setNotice({ ok: false, text: e.message }))
  }, [sourceKey])
  useEffect(load, [load, revision])
  useEffect(() => {
    // The sync result is secondary to the page and shows once it is known.
    api.dataSources.syncRun(sourceKey).then(setSync, () => undefined)
  }, [sourceKey])

  // A sync goes on when the page is left, so one found running is followed to its end too.
  useEffect(() => {
    if (!syncing) return
    const timer = setInterval(() => {
      api.dataSources.syncRun(sourceKey).then(
        (r) => {
          if (r.state === 'RUNNING') return
          setSync(r)
          setNotice(
            r.state === 'OK'
              ? { ok: true, text: `同步完成：${r.message ?? ''}` }
              : { ok: false, text: '同步失败', hint: r.message ?? undefined },
          )
          setRevision((n) => n + 1)
        },
        // Try again on the next turn.
        () => undefined,
      )
    }, SYNC_POLL_MS)
    return () => clearInterval(timer)
  }, [syncing, sourceKey])

  const uploaded = source?.type === 'FILE' && !source.connector && !source.builtIn
  useEffect(() => {
    if (uploaded) api.dataSources.file(sourceKey).then(setFile, () => undefined)
  }, [uploaded, sourceKey, revision])

  const run = async (kind: 'test' | 'sync' | 'file' | 'full') => {
    setBusy(kind)
    setNotice(null)
    try {
      if ((kind === 'file' || kind === 'full') && source) {
        await api.dataSources.pull(sourceKey, source.version, kind === 'full')
        setNotice({ ok: true, text: kind === 'full' ? '已完成全量核对' : '已刷新外部快照' })
      } else if (kind === 'test') {
        const r: TestResult = await api.dataSources.test(sourceKey)
        setNotice(
          r.ok
            ? { ok: true, text: `连接成功 · ${r.product} ${r.version} · ${r.latencyMs} ms` }
            : { ok: false, text: r.title, hint: r.hint },
        )
      } else {
        setSync(await api.dataSources.sync(sourceKey))
        return
      }
      setRevision((n) => n + 1)
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
      // A failed refresh is recorded too; show it.
      if (kind === 'file' || kind === 'full') load()
    } finally {
      setBusy(null)
    }
  }

  /** Changes a file source's content and reloads what shows it. */
  const changeFile = async (change: () => Promise<{ rows: number }>, done: string) => {
    setBusy('file')
    setNotice(null)
    try {
      const result = await change()
      setNotice({ ok: true, text: `${done}，共 ${result.rows} 行数据` })
      setUpdateOpen(false)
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
              <LineageButton name={source.name} target={{ kind: 'source', key: sourceKey }} />
              <button type="button" disabled={busy !== null} onClick={() => void run('test')}>
                {busy === 'test' ? '测试中…' : '测试连接'}
              </button>
              <button
                type="button"
                disabled={busy !== null || syncing}
                onClick={() => void run('sync')}
              >
                {syncing || busy === 'sync' ? '同步中…' : '同步元数据'}
              </button>
              {!source.builtIn && (
                <>
                  {source.connector ? (
                    <>
                      <button type="button" disabled={!!busy} onClick={() => void run('file')}>
                        {busy === 'file' ? '刷新中…' : '刷新外部快照'}
                      </button>
                      {source.refresh?.merge && (
                        <button type="button" disabled={!!busy} onClick={() => void run('full')}>
                          {busy === 'full' ? '核对中…' : '全量核对'}
                        </button>
                      )}
                    </>
                  ) : (
                    source.type === 'FILE' && (
                      <button
                        type="button"
                        disabled={busy !== null}
                        aria-expanded={updateOpen}
                        onClick={() => {
                          setUpdateOpen(!updateOpen)
                          setNotice(null)
                        }}
                      >
                        {updateOpen ? '取消更新' : '更新文件'}
                      </button>
                    )
                  )}
                  {source.type !== 'FILE' && (
                    <button type="button" disabled={busy !== null} onClick={() => onEdit(source)}>
                      编辑
                    </button>
                  )}
                  <button
                    type="button"
                    className="danger"
                    aria-haspopup="dialog"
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
          {confirmDelete &&
            (source.usageCount > 0 ? (
              <DeleteDialog
                title="删除数据源"
                name={source.name}
                onClose={() => setConfirmDelete(false)}
                alternative={
                  <Button
                    size="sm"
                    onPress={() => {
                      setConfirmDelete(false)
                      setTab('usage')
                    }}
                  >
                    查看引用
                  </Button>
                }
              >
                仍有 {source.usageCount} 个数据集在使用，请先解除引用。
              </DeleteDialog>
            ) : (
              <DeleteDialog
                title="删除数据源"
                name={source.name}
                onClose={() => setConfirmDelete(false)}
                onConfirm={remove}
              >
                已同步的表结构将一并删除，不可撤销。
              </DeleteDialog>
            ))}
          {notice && (
            <div
              role={notice.ok ? 'status' : 'alert'}
              className={notice.ok ? 'notice ok' : 'notice bad'}
            >
              <strong>{notice.text}</strong>
              {notice.hint && <span>{notice.hint}</span>}
            </div>
          )}
          {syncing && (
            <p role="status" className="note">
              正在后台同步元数据，可以离开此页面，完成后结果会保留在这里。
            </p>
          )}
          <p className="muted">
            上次同步：{syncText(source.lastSync)}
            {source.lastTest && ` · 上次连接检查：${formatTime(source.lastTest.testedAt)}`}
          </p>
          {!syncing && <SyncResult sourceKey={sourceKey} run={sync} summary={source.lastSync} />}
          {source.refresh && <SnapshotRefresh refresh={source.refresh} />}
          {source.type === 'FILE' && updateOpen && (
            <FileUpdate
              busy={busy !== null}
              sheet={file?.sheet}
              save={(data) => {
                data.set('version', String(source.version))
                return changeFile(() => api.dataSources.updateFile(source.key, data), '文件已更新')
              }}
            />
          )}
          {!source.builtIn && source.type !== 'FILE' && (
            <SyncSchedule sourceKey={sourceKey} revision={revision} />
          )}
          <div role="tablist" aria-label="数据源详情" className="tabs">
            {TABS.filter(([k]) => k !== 'files' || uploaded).map(([k, label]) => (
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
                key={revision}
                sourceKey={sourceKey}
                revision={revision}
                onModel={
                  onModel && source.status === 'OK' ? (t) => onModel(sourceKey, t) : undefined
                }
              />
            )}
            {tab === 'connection' && <ConnectionTab source={source} file={file} />}
            {tab === 'files' && file && (
              <FileHistory
                file={file}
                busy={busy !== null}
                onRestore={(target) =>
                  changeFile(
                    () => api.dataSources.restoreFile(source.key, source.version, target),
                    '已恢复历史版本',
                  )
                }
              />
            )}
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

function SnapshotRefresh({ refresh }: { refresh: SnapshotRefreshView }) {
  const failed = !!refresh.lastAt && !refresh.ok
  return (
    <section
      className={failed ? 'bi-snapshot-refresh failed' : 'bi-snapshot-refresh'}
      aria-label="快照刷新"
    >
      <p>
        <strong>最近刷新</strong> <span className="bi-num">{refreshResultText(refresh)}</span>
        {refresh.failures > 1 && `，已连续失败 ${refresh.failures} 次`}
      </p>
      {failed && (
        <p>
          {refresh.message}。当前仍使用
          {refresh.lastSuccessAt ? (
            <span className="bi-num"> {formatTime(refresh.lastSuccessAt)} </span>
          ) : (
            '之前'
          )}
          成功导入的数据。
        </p>
      )}
      <p className="muted bi-num">{refreshScheduleText(refresh)}</p>
      {refresh.merge && <p className="muted bi-num">{mergeText(refresh.merge)}</p>}
    </section>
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
  const [typeFilter, setTypeFilter] = useState<TableTypeFilter>('ALL')
  const [groupMode, setGroupMode] = useState<TableGroupMode>('auto')
  const [expandedOverrides, setExpandedOverrides] = useState<Record<string, boolean>>({})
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

  const tree = useMemo(
    () => buildTableTree(tables ?? [], { query: q, typeFilter, groupMode }),
    [tables, q, typeFilter, groupMode],
  )
  const defaultExpanded = useMemo(
    () => initialExpandedGroups(tree.groups, selected?.name ?? ''),
    [tree.groups, selected?.name],
  )
  const searching = q.trim().length > 0
  const isGroupOpen = (groupId: string) =>
    searching ? true : (expandedOverrides[groupId] ?? defaultExpanded.has(groupId))
  const allExpanded = tree.groups.length > 0 && tree.groups.every((g) => isGroupOpen(g.id))
  const showTypeFilter = tree.hasViews && tree.hasTables
  const isFiltered = searching || typeFilter !== 'ALL'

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
          placeholder="表名、Schema 或注释"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        {tables && tables.length > 0 && (
          <div className="bi-ds-tree-bar">
            <span className="bi-tree-count bi-num">
              {isFiltered
                ? `匹配 ${tree.matchedCount} / ${tree.totalCount}`
                : `共 ${tree.totalCount} 张`}
            </span>
            <div className="bi-tree-bar-controls">
              {showTypeFilter && (
                <div className="bi-tree-segmented" role="group" aria-label="按对象类型筛选">
                  {(
                    [
                      ['ALL', '全部'],
                      ['TABLE', '表'],
                      ['VIEW', '视图'],
                    ] as const
                  ).map(([value, label]) => (
                    <button
                      key={value}
                      type="button"
                      className={`bi-tree-seg-btn${typeFilter === value ? ' active' : ''}`}
                      aria-pressed={typeFilter === value}
                      onClick={() => setTypeFilter(value)}
                    >
                      {label}
                    </button>
                  ))}
                </div>
              )}
              {tree.canSwitchMode && (
                <div className="bi-tree-segmented" role="group" aria-label="分组方式">
                  <button
                    type="button"
                    className={`bi-tree-seg-btn${tree.mode === 'schema' ? ' active' : ''}`}
                    aria-pressed={tree.mode === 'schema'}
                    onClick={() => {
                      setGroupMode('schema')
                      setExpandedOverrides({})
                    }}
                  >
                    Schema
                  </button>
                  <button
                    type="button"
                    className={`bi-tree-seg-btn${tree.mode === 'layer' ? ' active' : ''}`}
                    aria-pressed={tree.mode === 'layer'}
                    onClick={() => {
                      setGroupMode('layer')
                      setExpandedOverrides({})
                    }}
                  >
                    分层
                  </button>
                </div>
              )}
              {tree.groups.length > 1 && !searching && (
                <button
                  type="button"
                  className="bi-tree-text-btn"
                  onClick={() => {
                    const target = !allExpanded
                    const next: Record<string, boolean> = {}
                    for (const g of tree.groups) next[g.id] = target
                    setExpandedOverrides(next)
                  }}
                >
                  {allExpanded ? '收起' : '展开'}
                </button>
              )}
            </div>
          </div>
        )}
        {tables === null && <p role="status">加载中…</p>}
        <ul aria-label="表" className="bi-ds-tree">
          {tree.groups.map((group) => {
            const isOpen = isGroupOpen(group.id)
            return (
              <li key={group.id} className="bi-ds-tree-group">
                <button
                  type="button"
                  className="bi-tree-group-btn"
                  aria-expanded={isOpen}
                  onClick={() => setExpandedOverrides((prev) => ({ ...prev, [group.id]: !isOpen }))}
                >
                  <span className="bi-tree-chevron" aria-hidden="true">
                    {isOpen ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
                  </span>
                  <span className="bi-tree-group-icon" aria-hidden="true">
                    {group.kind === 'schema' ? <Database size={13} /> : <Layers size={13} />}
                  </span>
                  <span className={`bi-tree-group-label${group.kind === 'schema' ? ' mono' : ''}`}>
                    {group.label}
                  </span>
                  <span className="bi-tree-group-count bi-num">{group.tables.length}</span>
                </button>
                {isOpen && (
                  <ul className="bi-tree-list">
                    {group.tables.map((t) => (
                      <li key={tableKey(t)}>
                        <button
                          type="button"
                          className="bi-ds-tree-item"
                          aria-current={selected?.name === t.name && selected.schema === t.schema}
                          onClick={() => open(t)}
                        >
                          <span className="bi-tree-item-icon" aria-hidden="true">
                            {t.type === 'VIEW' ? <Eye size={13} /> : <Table2 size={13} />}
                          </span>
                          <span className="bi-tree-item-main">
                            <span className="bi-tree-item-top">
                              <span className="bi-tree-name mono">
                                <HighlightText text={t.name} query={q} />
                              </span>
                              {t.type === 'VIEW' && <span className="bi-tree-badge">视图</span>}
                            </span>
                            <span className="bi-tree-remarks muted">
                              {t.remarks ? (
                                <HighlightText text={t.remarks} query={q} />
                              ) : (
                                `${t.schema || 'default'} · ${t.columnCount} 列`
                              )}
                            </span>
                          </span>
                          <span className="bi-tree-cols bi-num">{t.columnCount}</span>
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            )
          })}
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
            <LineageButton
              name={selected.name}
              label="表血缘"
              target={{ kind: 'source', key: sourceKey, table: selected.name }}
            />
            <table aria-label="字段" className="grid">
              <thead>
                <tr>
                  <th scope="col">字段</th>
                  <th scope="col">类型</th>
                  <th scope="col">可空</th>
                  <th scope="col">注释</th>
                  <th scope="col">影响分析</th>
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
                    <td>
                      {' '}
                      <LineageButton
                        name={c.name}
                        label="列影响"
                        target={{
                          kind: 'source',
                          key: sourceKey,
                          table: selected.name,
                          column: c.name,
                        }}
                      />
                    </td>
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

function ConnectionTab({ source, file }: { source: DataSourceView; file: FileView | null }) {
  const s = source.settings
  const rows: [string, string][] =
    source.type === 'FILE'
      ? [
          ['导入方式', source.connector ? '外部快照' : '文件快照'],
          ['当前文件', file?.fileName ?? '—'],
          ['工作表', file?.sheet ?? '—'],
          ['定时刷新文件名', (s.database ?? '—') + '.csv / .xlsx / .xls'],
        ]
      : source.builtIn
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

function FileUpdate({
  busy,
  sheet,
  save,
}: {
  busy: boolean
  sheet?: string | null
  save: (data: FormData) => Promise<void>
}) {
  const [replace, setReplace] = useState(false)
  return (
    <div className="form-layout">
      <form
        aria-label="更新文件"
        onSubmit={(e) => {
          e.preventDefault()
          void save(new FormData(e.currentTarget))
        }}
      >
        <fieldset disabled={busy}>
          <legend>更新文件数据</legend>
          <p className="mb-3 text-xs text-muted">
            保留已有模型、指标和看板。表头、列顺序和数据类型须与原文件一致。
          </p>
          <div className="bi-form-grid-2">
            <Field
              label="更新方式"
              hint={
                replace
                  ? '原数据将被替换，可以在「历史版本」中恢复。'
                  : '将所有新行加到末尾，不自动去重。'
              }
            >
              {(id, h) => (
                <BiSelect
                  id={id}
                  aria-describedby={h}
                  name="mode"
                  value={replace ? 'REPLACE' : 'APPEND'}
                  onChange={(e) => setReplace(e.target.value === 'REPLACE')}
                >
                  <option value="APPEND">追加数据</option>
                  <option value="REPLACE">覆盖全部数据</option>
                </BiSelect>
              )}
            </Field>
            <FileInput
              label="选择更新文件"
              hint="支持 CSV（UTF-8 或 GBK 编码）、XLSX、XLS，最大 5 MB。"
              preferred={sheet}
            />
          </div>
          {replace && (
            <div className="bi-choice-group">
              <label className="bi-choice">
                <input type="checkbox" required />
                我确认替换全部原数据
              </label>
            </div>
          )}
          <button type="submit" className="primary mt-3" disabled={busy}>
            {busy ? '正在更新…' : replace ? '确认覆盖' : '确认追加'}
          </button>
        </fieldset>
      </form>
    </div>
  )
}
