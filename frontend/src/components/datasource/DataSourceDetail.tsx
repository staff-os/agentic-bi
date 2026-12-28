import { Button } from '@heroui/react'
import { LineageDialog } from '../LineageCenter'
import {
  ArrowLeft,
  ChevronRight,
  Database,
  Ellipsis,
  Network,
  Pencil,
  PlugZap,
  RefreshCw,
  Search,
  Table2,
  Trash2,
  History,
  CircleCheck,
  FileUp,
  ListChecks,
} from 'lucide-react'
import { useContext, useCallback, useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  SSL_LABEL,
  STATUS_LABEL,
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
  type SourceStatus,
  type SyncRunView,
  type TableSummary,
  type TestResult,
  type Usage,
} from '../../lib/datasource'
import { TablesTab } from './TablesTab'
import { ColumnFinder, type TableFocus } from './ColumnFinder'
import { Field } from '../Field'
import { ActionMenu, DeleteDialog, BiSelect, StatusChip, type MenuAction } from '../ui'
import { LineageAccess } from '../../lib/lineageAccess'
import { FileHistory } from './FileHistory'
import { FileInput } from './FileInput'
import { SyncResult } from './SyncResult'
import { SyncSchedule } from './SyncSchedule'

const SYNC_POLL_MS = 1500

function StatusBadge({ status }: { status: SourceStatus }) {
  const color = status === 'OK' ? 'success' : status === 'FAILED' ? 'danger' : 'warning'
  return (
    <StatusChip color={color} className={`status-${status.toLowerCase()}`}>
      {STATUS_LABEL[status]}
    </StatusChip>
  )
}

type Tab = 'overview' | 'tables' | 'connection' | 'files' | 'usage' | 'activity'
const TABS: [Tab, string][] = [
  ['overview', '概览'],
  ['tables', '表与字段'],
  ['connection', '连接信息'],
  ['files', '历史版本'],
  ['usage', '引用'],
  ['activity', '操作记录'],
]

interface Props {
  sourceKey: string
  initialPanel?: 'tables' | 'connection' | 'update'
  onBack: () => void
  onEdit: (s: DataSourceView) => void
  onDeleted: () => void
  /** Starts a dataset on one of the source's tables. */
  onModel?: (dataSource: string, table: string) => void
}

/** One data source: status and actions, with tables, connection, usage and activity tabs. */
export function DataSourceDetail({
  sourceKey,
  initialPanel,
  onBack,
  onEdit,
  onDeleted,
  onModel,
}: Props) {
  const allowed = useContext(LineageAccess)
  const [activityRevision, setActivityRevision] = useState(0)
  const [lineage, setLineage] = useState(false)
  const [search, setSearch] = useState({ q: '', type: '', offset: 0 })
  const [finding, setFinding] = useState(false)
  const [focus, setFocus] = useState<TableFocus | null>(null)
  const [tables, setTables] = useState<TableSummary[] | null>(null)
  const [tableError, setTableError] = useState('')
  const [source, setSource] = useState<DataSourceView | null>(null)
  const [tab, setTab] = useState<Tab>(initialPanel === 'connection' ? 'connection' : 'tables')
  const [busy, setBusy] = useState<'test' | 'sync' | 'delete' | 'file' | 'full' | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string; hint?: string } | null>(null)
  const [updateOpen, setUpdateOpen] = useState(initialPanel === 'update')
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [revision, setRevision] = useState(0)
  const [sync, setSync] = useState<SyncRunView | null>(null)
  const [file, setFile] = useState<FileView | null>(null)
  const syncing = sync?.state === 'RUNNING'

  useEffect(() => {
    let active = true
    api.dataSources.tables(sourceKey).then(
      (data) => {
        if (active) {
          setTables(data)
          setTableError('')
        }
      },
      (e: Error) => {
        if (active) setTableError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [sourceKey, revision])

  const openTable = (target: TableFocus) => {
    setFocus(target)
    setFinding(false)
    setTab('tables')
  }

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

  const actions: MenuAction[] = []
  if (source && allowed)
    actions.push({
      label: '查看血缘',
      icon: Network,
      onSelect: () => setLineage(true),
    })
  if (source && !source.builtIn) {
    if (source.type !== 'FILE')
      actions.push({ label: '编辑', icon: Pencil, onSelect: () => onEdit(source) })
    actions.push({
      label: '删除',
      icon: Trash2,
      separated: true,
      onSelect: () => setConfirmDelete(true),
    })
  }
  return (
    <div className="bi-ds-page">
      <button type="button" className="bi-ds-link bi-ds-back" onClick={onBack}>
        <ArrowLeft size={16} />
        返回列表
      </button>
      {!source && !notice && <p role="status">加载中…</p>}
      {source && (
        <>
          <div className="page-head">
            <div className="bi-ds-heading">
              <Database size={25} aria-hidden="true" />
              <div>
                <h2>
                  {source.name} <StatusBadge status={source.status} />
                </h2>
                <p className="muted">
                  {source.typeLabel} · <span className="mono">{source.address}</span>
                  {source.builtIn && (
                    <span title="只能测试和同步，不能在界面修改或删除。">
                      {' '}
                      · 内置数据源由部署配置管理
                    </span>
                  )}
                </p>
              </div>
            </div>
            <div className="actions">
              <button type="button" disabled={busy !== null} onClick={() => void run('test')}>
                <PlugZap size={15} />
                {busy === 'test' ? '测试中…' : '测试连接'}
              </button>
              <button
                className="primary"
                type="button"
                disabled={busy !== null || syncing}
                onClick={() => void run('sync')}
              >
                <RefreshCw size={15} />
                {syncing || busy === 'sync' ? '同步中…' : '同步元数据'}
              </button>
              <ActionMenu label="数据源更多操作" iconOnly isDisabled={!!busy} actions={actions}>
                <Ellipsis size={18} />
              </ActionMenu>
            </div>
          </div>
          {lineage && allowed && (
            <LineageDialog
              name={source.name}
              target={{ kind: 'source', key: sourceKey }}
              onClose={() => setLineage(false)}
            />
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
          {!syncing && (
            <SyncResult sourceKey={sourceKey} run={sync} summary={source.lastSync}>
              <span className="bi-ds-sync-text bi-num">
                {source.lastSync && sync?.state !== 'FAILED' && <CircleCheck size={15} />}
                {source.lastSync && (sync?.state === 'FAILED' ? '上次成功同步 ' : '上次同步 ')}
                {syncText(source.lastSync)}
              </span>
              {!source.builtIn && source.type !== 'FILE' && (
                <SyncSchedule
                  sourceKey={sourceKey}
                  revision={revision}
                  onSaved={() => setActivityRevision((n) => n + 1)}
                />
              )}
              {uploaded && (
                <button
                  type="button"
                  className="bi-ds-link"
                  disabled={!!busy}
                  aria-expanded={updateOpen}
                  onClick={() => {
                    setUpdateOpen(!updateOpen)
                    setNotice(null)
                  }}
                >
                  <FileUp size={15} />
                  {updateOpen ? '取消更新' : '更新文件'}
                </button>
              )}
            </SyncResult>
          )}
          {source.refresh && (
            <SnapshotRefresh refresh={source.refresh} busy={busy} onRefresh={run} />
          )}
          {uploaded && updateOpen && (
            <FileUpdate
              busy={busy !== null}
              sheet={file?.sheet}
              save={(data) => {
                data.set('version', String(source.version))
                return changeFile(() => api.dataSources.updateFile(source.key, data), '文件已更新')
              }}
            />
          )}
          <div className="bi-ds-tabs">
            <div role="tablist" aria-label="数据源详情">
              {TABS.filter(([k]) => k !== 'files' || uploaded).map(([k, label]) => (
                <button
                  type="button"
                  role="tab"
                  key={k}
                  id={`ds-tab-${k}`}
                  aria-selected={tab === k}
                  tabIndex={tab === k ? 0 : -1}
                  onKeyDown={(e) => {
                    const list = e.currentTarget.parentElement
                    if (!list) return
                    const buttons = Array.from(list.querySelectorAll('button'))
                    const index = buttons.indexOf(e.currentTarget)
                    const target = {
                      ArrowLeft: (index + buttons.length - 1) % buttons.length,
                      ArrowRight: (index + 1) % buttons.length,
                      Home: 0,
                      End: buttons.length - 1,
                    }[e.key]
                    if (target === undefined) return
                    e.preventDefault()
                    buttons[target]?.focus()
                    buttons[target]?.click()
                  }}
                  aria-controls={`ds-panel-${k}`}
                  onClick={() => setTab(k)}
                >
                  {label}
                  {k === 'usage' && ` (${source.usageCount})`}
                </button>
              ))}
            </div>
            {tab === 'tables' && (
              <button
                className="bi-ds-link"
                type="button"
                aria-pressed={finding}
                onClick={() => setFinding(!finding)}
              >
                {finding ? (
                  <>
                    <ArrowLeft size={15} />
                    返回表目录
                  </>
                ) : (
                  <>
                    <Search size={15} />
                    跨表搜索
                  </>
                )}
              </button>
            )}
          </div>
          <section role="tabpanel" id={`ds-panel-${tab}`} aria-labelledby={`ds-tab-${tab}`}>
            {tab === 'overview' && (
              <SourceOverview
                source={source}
                tables={tables}
                revision={revision + activityRevision}
                onTab={(next) => {
                  setFinding(false)
                  setTab(next)
                }}
                onOpen={openTable}
                error={tableError}
              />
            )}
            {tab === 'tables' && finding && (
              <ColumnFinder
                key={revision}
                search={search}
                setSearch={setSearch}
                sourceKey={sourceKey}
                onOpen={openTable}
              />
            )}
            {tab === 'tables' &&
              !finding &&
              (tableError ? (
                <p role="alert">{tableError}</p>
              ) : !tables ? (
                <p role="status">加载表目录…</p>
              ) : (
                <TablesTab
                  key={revision}
                  tables={tables}
                  sourceKey={sourceKey}
                  focus={focus}
                  onOpen={openTable}
                  onModel={
                    onModel && source.status === 'OK' ? (t) => onModel(sourceKey, t) : undefined
                  }
                />
              ))}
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
            {tab === 'activity' && (
              <ActivityTab sourceKey={sourceKey} revision={revision + activityRevision} />
            )}
          </section>
        </>
      )}
      {!source && notice && (
        <p role="alert" className="error">
          {notice.text}
        </p>
      )}
    </div>
  )
}

function SourceOverview({
  source,
  tables,
  error,
  revision,
  onTab,
  onOpen,
}: {
  source: DataSourceView
  tables: TableSummary[] | null
  error: string
  revision: number
  onTab: (tab: Tab) => void
  onOpen: (target: TableFocus) => void
}) {
  const test = source.lastTest
  return (
    <div className="bi-ds-overview">
      <div className="bi-ds-stack">
        <section className="bi-ds-card">
          <div className="bi-ds-between">
            <h3>连接状态</h3>
            <button type="button" className="bi-ds-link" onClick={() => onTab('connection')}>
              连接信息
              <ChevronRight size={14} />
            </button>
          </div>
          <p className="mono">{source.key}</p>
          {source.description && <p>{source.description}</p>}
          <p className="muted bi-num">
            {test
              ? `上次检查 · ${formatTime(test.testedAt)} · ${test.ok ? '连接成功 · ' + test.latencyMs + ' ms' : test.title}`
              : '尚未检查连接'}
          </p>
          {test && !test.ok && <p>{test.hint}</p>}
        </section>
        <section className="bi-ds-card">
          <div className="bi-ds-between">
            <h3>数据表 {tables && <span className="muted bi-num">({tables.length})</span>}</h3>
            <button type="button" className="bi-ds-link" onClick={() => onTab('tables')}>
              全部表与字段
              <ChevronRight size={14} />
            </button>
          </div>
          {error ? (
            <p role="alert">{error}</p>
          ) : !tables ? (
            <p role="status">加载中…</p>
          ) : !tables.length ? (
            <p className="muted">还没有同步到表</p>
          ) : (
            tables.slice(0, 5).map((t) => (
              <button
                type="button"
                className="bi-ds-summary"
                key={JSON.stringify([t.schema, t.name])}
                onClick={() => onOpen(t)}
              >
                <Table2 size={16} />
                <span className="mono">
                  {t.schema && t.schema + '.'}
                  {t.name}
                </span>
                <span className="muted bi-num">{t.columnCount} 个字段</span>
                <ChevronRight size={14} />
              </button>
            ))
          )}
        </section>
      </div>
      <section className="bi-ds-card">
        <div className="bi-ds-between">
          <h3>最近动态</h3>
          <button type="button" className="bi-ds-link" onClick={() => onTab('activity')}>
            全部记录
            <ChevronRight size={14} />
          </button>
        </div>
        <ActivityTab recent sourceKey={source.key} revision={revision} />
      </section>
    </div>
  )
}

function SnapshotRefresh({
  refresh,
  busy,
  onRefresh,
}: {
  refresh: SnapshotRefreshView
  busy: string | null
  onRefresh: (kind: 'file' | 'full') => Promise<void>
}) {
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
      <div className="actions">
        <button type="button" disabled={!!busy} onClick={() => void onRefresh('file')}>
          <RefreshCw size={14} />
          {busy === 'file' ? '刷新中…' : '刷新外部快照'}
        </button>
        {refresh.merge && (
          <button type="button" disabled={!!busy} onClick={() => void onRefresh('full')}>
            <ListChecks size={14} />
            {busy === 'full' ? '核对中…' : '全量核对'}
          </button>
        )}
      </div>
      {refresh.merge && <p className="muted bi-num">{mergeText(refresh.merge)}</p>}
    </section>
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
  rows.unshift(
    ['标识', source.key],
    ['说明', source.description || '—'],
    ['上次连接检查', source.lastTest ? formatTime(source.lastTest.testedAt) : '尚未检查'],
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

export function UsageTab({ sourceKey }: { sourceKey: string }) {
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

export function ActivityTab({
  sourceKey,
  revision,
  recent = false,
}: {
  sourceKey: string
  revision: number
  recent?: boolean
}) {
  const [rows, setRows] = useState<AuditEntry[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    let active = true
    api.dataSources.activity(sourceKey, recent ? 5 : undefined).then(
      (data) => {
        if (active) {
          setRows(data)
          setError(null)
        }
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [sourceKey, revision, recent])
  if (error) return <p role="alert">{error}</p>
  if (!rows) return <p role="status">加载中…</p>
  if (rows.length === 0) return <p className="empty">暂无操作记录。</p>
  if (recent)
    return (
      <ol className="bi-ds-timeline">
        {rows.map((r, i) => (
          <li key={i}>
            <History size={16} />
            <div>
              <strong>{actionLabel(r.action)}</strong> · {r.outcome === 'ok' ? '成功' : '失败'}
              <p className="muted bi-num">
                {formatTime(r.at)} · {r.user}
              </p>
            </div>
          </li>
        ))}
      </ol>
    )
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
