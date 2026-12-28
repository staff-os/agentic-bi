import { Button } from '@heroui/react'
import {
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  ChevronRight,
  Columns3,
  FileUp,
  Layers,
  PlugZap,
  RefreshCw,
  Search,
  Table2,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  formatTime,
  refreshResultText,
  refreshScheduleText,
  STATUS_LABEL,
  type DataSourceView,
  type TableSummary,
} from '../../lib/datasource'
import { ColumnFinder, type TableFocus } from './ColumnFinder'
import { ActivityTab, UsageTab } from './DataSourceDetail'
import { SyncSchedule } from './SyncSchedule'
import { TableDetail } from './TablesTab'
import type { SourceAction, SourceNotice } from './useSourceList'
import type { SourcePanel } from './SourceCatalog'

type Tab = 'overview' | 'tables' | 'usage' | 'activity'
interface Props {
  source: DataSourceView
  busy?: SourceAction
  blocked: boolean
  notice?: SourceNotice
  onRun: (action: SourceAction) => void
  onOpen: (panel?: SourcePanel) => void
  onModel?: (table: string) => void
}

function FailedSync({ sourceKey }: { sourceKey: string }) {
  const [message, setMessage] = useState('')
  useEffect(() => {
    let active = true
    api.dataSources.syncRun(sourceKey).then(
      (run) => {
        if (active && run.state === 'FAILED') setMessage(run.message ?? '')
      },
      () => undefined,
    )
    return () => {
      active = false
    }
  }, [sourceKey])
  return (
    <p className="bi-source-message" data-failed>
      最近一次同步失败{message && ' · ' + message}
    </p>
  )
}

function Maintenance({ source: s, busy, blocked, onRun, onOpen }: Props) {
  const syncing = s.syncState === 'RUNNING'
  if (s.type === 'FILE') {
    if (s.refresh)
      return (
        <Button
          variant="secondary"
          size="sm"
          isDisabled={blocked || syncing}
          onPress={() => onRun('refresh')}
        >
          <RefreshCw size={14} aria-hidden="true" />
          {busy === 'refresh' ? '刷新中…' : '刷新外部快照'}
        </Button>
      )
    if (s.connector || s.builtIn) return null
    return (
      <Button variant="secondary" size="sm" onPress={() => onOpen('update')}>
        <FileUp size={14} aria-hidden="true" />
        更新文件
      </Button>
    )
  }
  return (
    <>
      <Button
        variant="outline"
        size="sm"
        isDisabled={blocked || syncing}
        onPress={() => onRun('test')}
      >
        <PlugZap size={14} aria-hidden="true" />
        {busy === 'test' ? '测试中…' : '测试连接'}
      </Button>
      <Button
        variant="outline"
        size="sm"
        isDisabled={blocked || syncing}
        onPress={() => onRun('sync')}
      >
        <RefreshCw size={14} aria-hidden="true" />
        {syncing || busy === 'sync' ? '同步中…' : '同步元数据'}
      </Button>
    </>
  )
}

export function SourcePreview(props: Props) {
  const { source: s, notice, onOpen } = props
  const [tab, setTab] = useState<Tab>('overview')
  const [focus, setFocus] = useState<TableFocus | null>(null)
  const tabs: [Tab, string][] = [
    ['overview', '概览'],
    ['tables', '表与字段'],
    ['usage', '引用 ' + s.usageCount],
    ['activity', '操作记录'],
  ]
  const sync = s.lastSync
  const file = s.type === 'FILE'
  const openTable = (target: TableFocus) => {
    setFocus(target)
    setTab('tables')
  }
  const key = JSON.stringify([s.key, sync?.at, s.syncState === 'OK', s.refresh?.lastSuccessAt])
  return (
    <section className="bi-metric-preview bi-source-preview" aria-label="数据源预览">
      <div className="bi-source-head">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <h3 className="text-xl font-semibold">{s.name}</h3>
            <span
              className="bi-ds-state"
              data-status={
                s.status === 'FAILED' ? 'FAILED' : s.status === 'OK' ? 'PUBLISHED' : 'DRAFT'
              }
            >
              {STATUS_LABEL[s.status]}
            </span>
            {s.builtIn && <span className="bi-metric-status">内置</span>}
          </div>
          <p className="mt-1 text-[13px] text-muted">
            {s.typeLabel} · <span className="mono">{s.key}</span>
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Maintenance {...props} />
          <Button size="sm" variant="secondary" onPress={() => onOpen()}>
            完整详情
            <ArrowUpRight size={14} aria-hidden="true" />
          </Button>
        </div>
      </div>
      <div role="group" aria-label="预览内容" className="bi-metric-tabs">
        {tabs.map(([id, label]) => (
          <button
            type="button"
            key={id}
            aria-pressed={tab === id}
            onClick={() => {
              setFocus(null)
              setTab(id)
            }}
          >
            {label}
          </button>
        ))}
      </div>
      {notice && (
        <p
          role={notice.ok ? 'status' : 'alert'}
          className="bi-source-message"
          data-failed={!notice.ok || undefined}
        >
          {notice.text}
        </p>
      )}
      {s.syncState === 'RUNNING' && (
        <p role="status" className="bi-source-message">
          元数据同步中，可以切换到其他数据源。
        </p>
      )}
      {tab === 'overview' && (
        <>
          {s.status === 'FAILED' && (
            <p className="bi-source-message" data-failed>
              连接失败 · {s.lastTest?.hint || s.lastTest?.title || '请检查连接配置'}
            </p>
          )}
          {s.syncState === 'FAILED' && <FailedSync sourceKey={s.key} />}
          {s.refresh?.lastAt && !s.refresh.ok && (
            <p className="bi-source-message" data-failed>
              刷新失败 · {s.refresh.message || '请检查快照来源'}。仍使用
              {s.refresh.lastSuccessAt ? ' ' + formatTime(s.refresh.lastSuccessAt) + ' ' : '之前'}
              成功导入的数据。
            </p>
          )}
          <div className="bi-source-counts">
            <button type="button" className="bi-count-button" onClick={() => setTab('tables')}>
              <span>
                <Table2 size={15} aria-hidden="true" />
                已同步表
              </span>
              <b className="bi-num">
                {sync?.tables.toLocaleString() ?? '—'}
                <small>张</small>
              </b>
            </button>
            <ArrowRight size={15} aria-hidden="true" />
            <button type="button" className="bi-count-button" onClick={() => setTab('tables')}>
              <span>
                <Columns3 size={15} aria-hidden="true" />
                字段
              </span>
              <b className="bi-num">
                {sync?.columns.toLocaleString() ?? '—'}
                <small>个</small>
              </b>
            </button>
            <ArrowRight size={15} aria-hidden="true" />
            <button type="button" className="bi-count-button" onClick={() => setTab('usage')}>
              <span>
                <Layers size={15} aria-hidden="true" />
                引用数据集
              </span>
              <b className="bi-num">
                {s.usageCount}
                <small>个</small>
              </b>
            </button>
          </div>
          {sync?.truncated && (
            <p className="mt-2 text-xs text-muted">仅同步了部分表，数量仅覆盖已同步的结构。</p>
          )}
          <div className="bi-ds-title">
            <h4>{file ? (s.connector ? '外部快照' : '文件信息') : '连接信息'}</h4>
            <button
              type="button"
              className="bi-ds-link-button"
              onClick={() => onOpen('connection')}
            >
              查看配置 →
            </button>
          </div>
          <dl className="bi-metric-props">
            <div>
              <dt>{file ? '来源' : '连接地址'}</dt>
              <dd className="mono">{s.address || '—'}</dd>
            </div>
            {!file && (
              <div>
                <dt>最近检查</dt>
                <dd>
                  {s.lastTest
                    ? formatTime(s.lastTest.testedAt) +
                      ' · ' +
                      (s.lastTest.ok
                        ? '连接成功 · ' + s.lastTest.latencyMs + ' ms'
                        : s.lastTest.title)
                    : '尚未检查'}
                </dd>
              </div>
            )}
            <div>
              <dt>{file ? '结构更新' : '上次成功同步'}</dt>
              <dd>{sync ? formatTime(sync.at) : '尚未同步'}</dd>
            </div>
            {!file && !s.builtIn && (
              <div>
                <dt>同步计划</dt>
                <dd>
                  <SyncSchedule sourceKey={s.key} revision={s.version} />
                </dd>
              </div>
            )}
            {s.refresh && (
              <>
                <div>
                  <dt>最近刷新</dt>
                  <dd>{refreshResultText(s.refresh)}</dd>
                </div>
                <div>
                  <dt>刷新计划</dt>
                  <dd>{refreshScheduleText(s.refresh)}</dd>
                </div>
              </>
            )}
            <div>
              <dt>配置更新</dt>
              <dd>
                {formatTime(s.updatedAt)} {s.updatedBy}
              </dd>
            </div>
          </dl>
        </>
      )}
      {(tab === 'overview' || tab === 'tables') && (
        <SourceTables
          key={key}
          sourceKey={s.key}
          overview={tab === 'overview'}
          focus={focus}
          onOpen={openTable}
          clear={() => setFocus(null)}
          showAll={() => setTab('tables')}
          onModel={props.onModel}
        />
      )}
      {tab === 'usage' && <UsageTab sourceKey={s.key} />}
      {tab === 'activity' && (
        <div className="bi-source-activity">
          <ActivityTab
            sourceKey={s.key}
            revision={s.version}
            key={JSON.stringify([s.lastTest?.testedAt, sync?.at, s.syncState, s.refresh?.lastAt])}
          />
        </div>
      )}
    </section>
  )
}

function SourceTables({
  sourceKey,
  overview,
  focus,
  onOpen,
  clear,
  showAll,
  onModel,
}: {
  sourceKey: string
  overview: boolean
  focus: TableFocus | null
  onOpen: (target: TableFocus) => void
  clear: () => void
  showAll: () => void
  onModel?: (table: string) => void
}) {
  const [tables, setTables] = useState<TableSummary[]>()
  const [error, setError] = useState('')
  const [finding, setFinding] = useState(false)
  const [q, setQ] = useState('')
  const [search, setSearch] = useState({ q: '', type: '', offset: 0 })
  const [count, setCount] = useState(30)
  useEffect(() => {
    let live = true
    api.dataSources.tables(sourceKey).then(
      (list) => {
        if (live) setTables(list)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [sourceKey])
  if (error) return <p role="alert">{error}</p>
  if (!tables) return <p role="status">正在加载表目录…</p>
  const table = focus && tables.find((t) => t.name === focus.name && t.schema === focus.schema)
  if (!overview && focus)
    return (
      <div className="bi-ds-page">
        <button className="bi-ds-link" type="button" onClick={clear}>
          <ArrowLeft size={14} aria-hidden="true" />
          返回{finding ? '搜索结果' : '表目录'}
        </button>
        {table ? (
          <TableDetail
            key={JSON.stringify([table.schema, table.name])}
            sourceKey={sourceKey}
            table={table}
            column={focus.column}
            onModel={onModel}
          />
        ) : (
          <p>表结构已更新，请返回表目录重新选择。</p>
        )}
      </div>
    )
  const needle = overview ? '' : q.trim().toLowerCase()
  const matched = !needle
    ? tables
    : tables.filter((t) =>
        [t.schema, t.name, t.remarks].some((s) => s?.toLowerCase().includes(needle)),
      )
  const visible = matched.slice(0, overview ? 3 : count)
  return (
    <>
      {overview ? (
        <div className="bi-ds-title">
          <h4>表结构</h4>
          <button type="button" className="bi-ds-link-button" onClick={showAll}>
            查看全部 {tables.length} 张表 →
          </button>
        </div>
      ) : (
        <div className="bi-inline-row mb-3 flex-wrap gap-2">
          {!finding && (
            <label className="relative min-w-0 flex-1">
              <Search
                size={15}
                className="pointer-events-none absolute top-1/2 left-2.5 -translate-y-1/2 text-muted"
                aria-hidden="true"
              />
              <input
                className="bi-input bi-input-sm w-full pl-8"
                aria-label="搜索表"
                placeholder="表名、Schema 或注释"
                type="search"
                value={q}
                onChange={(e) => {
                  setQ(e.target.value)
                  setCount(30)
                }}
              />
            </label>
          )}
          <Button
            size="sm"
            variant="secondary"
            aria-pressed={finding}
            onPress={() => setFinding(!finding)}
          >
            {finding ? '返回表目录' : '跨表搜索'}
          </Button>
        </div>
      )}
      {!overview && finding ? (
        <div className="bi-ds-page">
          <ColumnFinder
            sourceKey={sourceKey}
            search={search}
            setSearch={setSearch}
            onOpen={onOpen}
          />
        </div>
      ) : (
        <>
          {visible.map((t) => (
            <button
              type="button"
              className="bi-source-table-button"
              key={JSON.stringify([t.schema, t.name])}
              onClick={() => onOpen({ schema: t.schema, name: t.name })}
            >
              <Table2 size={15} aria-hidden="true" />
              <span className="mono truncate" title={t.name}>
                {t.schema && t.schema + '.'}
                {t.name}
              </span>
              <span className="truncate text-xs text-muted">{t.remarks}</span>
              <span className="bi-num text-xs text-muted">{t.columnCount} 字段</span>
              <ChevronRight size={14} aria-hidden="true" />
            </button>
          ))}
          {!visible.length && (
            <p className="text-sm text-muted">
              {tables.length ? '没有匹配的表。' : '还没有同步到表。'}
            </p>
          )}
          {!overview && visible.length < matched.length && (
            <button
              type="button"
              className="bi-ds-link-button mt-2"
              onClick={() => setCount((c) => c + 30)}
            >
              显示更多（{visible.length} / {matched.length}）
            </button>
          )}
        </>
      )}
    </>
  )
}
