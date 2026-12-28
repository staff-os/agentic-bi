import { Button, Spinner } from '@heroui/react'
import {
  ArrowDown,
  ArrowUp,
  ChevronsUpDown,
  Database,
  FileSpreadsheet,
  Globe,
  Plus,
  Search,
  RefreshCw,
  TriangleAlert,
} from 'lucide-react'
import type { Dispatch, SetStateAction } from 'react'
import { formatTime, STATUS_LABEL, type DataSourceView, type TypeView } from '../../lib/datasource'
import {
  filterSources,
  initialSourceCatalog,
  ISSUE_LABEL,
  lastCheck,
  lastSync,
  sourceIssues,
  type SourceCatalogState,
  type SourceSort,
} from '../../lib/sourceCatalog'
import { BiSelect, EmptyState, PageHeader } from '../ui'
import { CatalogSwitch, PagedCatalog } from '../ui/PagedCatalog'
import { useSourceList } from './useSourceList'
import { SourcePreview } from './SourcePreview'

export type SourcePanel = 'tables' | 'connection' | 'update'
interface Props {
  types: TypeView[]
  state: SourceCatalogState
  setState: Dispatch<SetStateAction<SourceCatalogState>>
  onCreate: () => void
  onOpen: (key: string, panel?: SourcePanel) => void
  onModel?: (key: string, table: string) => void
}

function SourceState({ source, split = false }: { source: DataSourceView; split?: boolean }) {
  const issues = sourceIssues(source)
    .filter((k) => k !== 'untested')
    .map((k) => ISSUE_LABEL[k])
  if (split && issues.length)
    return (
      <span className="bi-ds-issue" title={issues.join('、')}>
        {issues[0]}
        {issues.length > 1 ? ' +' + (issues.length - 1) : ''}
      </span>
    )
  if (split && source.syncState === 'RUNNING')
    return <span className="text-xs text-muted">同步中</span>
  return (
    <span
      className="bi-ds-state"
      data-status={
        source.status === 'OK' ? 'PUBLISHED' : source.status === 'FAILED' ? 'FAILED' : 'DRAFT'
      }
    >
      {STATUS_LABEL[source.status]}
    </span>
  )
}

function shortTime(at?: string | null) {
  return at ? formatTime(at).slice(5) : '—'
}

function SourceCells({ source: s }: { source: DataSourceView }) {
  const failure = sourceIssues(s)
    .filter((k) => k === 'sync' || k === 'refresh')
    .map((k) => ISSUE_LABEL[k])
    .join('、')
  const time = lastSync(s)
  return (
    <>
      <td className="bi-src-type" title={s.typeLabel}>
        {s.typeLabel}
      </td>
      <td className="bi-src-address mono" title={s.address}>
        {s.address}
      </td>
      <td className="bi-src-status">
        <SourceState source={s} />
        {failure && <span className="bi-src-narrow-issue">{failure}</span>}
      </td>
      <td className="bi-src-tables bi-num">{s.lastSync?.tables ?? '—'}</td>
      <td className="bi-src-used bi-num">{s.usageCount}</td>
      <td className="bi-src-check bi-num" title={formatTime(lastCheck(s))}>
        {shortTime(lastCheck(s))}
      </td>
      <td className="bi-src-sync bi-num" title={failure || formatTime(time)}>
        {failure ? (
          <span className="bi-ds-issue">{failure}</span>
        ) : s.syncState === 'RUNNING' ? (
          '同步中'
        ) : (
          shortTime(time)
        )}
      </td>
    </>
  )
}

export function SourceCatalog({ state, setState, types, onOpen, onModel, onCreate }: Props) {
  const { rows, notice, error, pending, refreshing, run, refresh } = useSourceList()
  const { q, type, status, issue, usage, split, selected, sort, descending, limit } = state
  const { shown, choices, issues } = filterSources(rows ?? [], types, state)
  const update = (patch: Partial<SourceCatalogState>) => setState((prev) => ({ ...prev, ...patch }))
  const filter = (patch: Partial<SourceCatalogState>) => update({ ...patch, selected: null })
  const reset = () => setState({ ...initialSourceCatalog, split, limit })
  const active = shown.find((r) => r.key === selected) ?? shown[0]
  const filtered = !!(q || type || status || usage || issue)
  const onlyFailures = !!issue && issue !== 'untested'
  const heading = (field: SourceSort, label: string, className?: string) => {
    const sorted = sort === field
    const Icon = sorted ? (descending ? ArrowDown : ArrowUp) : ChevronsUpDown
    return (
      <th
        className={className}
        scope="col"
        aria-sort={sorted ? (descending ? 'descending' : 'ascending') : 'none'}
      >
        <button
          className="bi-sort-button"
          type="button"
          onClick={() =>
            filter({ sort: sorted && descending ? null : field, descending: sorted && !descending })
          }
        >
          {label}
          <Icon size={13} aria-hidden="true" />
        </button>
      </th>
    )
  }
  return (
    <>
      <PageHeader
        title="数据源"
        badges={rows && <span className="bi-metric-status bi-num">{rows.length}</span>}
        actions={
          <>
            <Button
              size="sm"
              variant="ghost"
              aria-label="刷新数据源列表"
              isIconOnly
              isDisabled={!!pending || refreshing}
              onPress={refresh}
            >
              <RefreshCw size={15} aria-hidden="true" />
            </Button>
            <Button size="sm" variant="primary" className="primary gap-1.5" onPress={onCreate}>
              <Plus size={15} aria-hidden="true" />
              新建数据源
            </Button>
          </>
        }
      />
      <div className="filters bi-inline-row bi-catalog-tools">
        <div className="bi-metric-search relative">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索数据源"
            className="bi-input bi-input-sm w-full pr-2 pl-9"
            placeholder="按名称、标识或地址搜索"
            value={q}
            onChange={(e) => filter({ q: e.target.value })}
          />
        </div>
        <BiSelect
          aria-label="类型"
          size="sm"
          value={type}
          onChange={(e) => filter({ type: e.target.value as SourceCatalogState['type'] })}
        >
          <option value="">全部类型</option>
          {type && !choices.some((t) => t.type === type) && (
            <option value={type}>{type}（0）</option>
          )}
          {choices.map((t) => (
            <option key={t.type} value={t.type}>
              {t.label} · {t.count}
            </option>
          ))}
        </BiSelect>
        <BiSelect
          aria-label="状态"
          size="sm"
          value={status}
          onChange={(e) => filter({ status: e.target.value as SourceCatalogState['status'] })}
        >
          <option value="">全部状态</option>
          {Object.entries(STATUS_LABEL).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </BiSelect>
        <BiSelect
          aria-label="引用情况"
          size="sm"
          value={usage}
          onChange={(e) => filter({ usage: e.target.value as SourceCatalogState['usage'] })}
        >
          <option value="">全部引用</option>
          <option value="used">有引用</option>
          <option value="unused">未引用</option>
        </BiSelect>
        <BiSelect
          aria-label="异常类型"
          size="sm"
          value={issue}
          onChange={(e) => filter({ issue: e.target.value as SourceCatalogState['issue'] })}
        >
          <option value="">异常类型</option>
          <option value="any">全部异常 · {issues.any}</option>
          {Object.entries(ISSUE_LABEL).map(([key, label]) => (
            <option key={key} value={key}>
              {label} · {issues[key as keyof typeof ISSUE_LABEL]}
            </option>
          ))}
        </BiSelect>
        <Button
          size="sm"
          variant={onlyFailures ? 'primary' : 'outline'}
          className="bi-src-attention"
          aria-pressed={onlyFailures}
          onPress={() => filter({ issue: onlyFailures ? '' : 'any' })}
        >
          <TriangleAlert size={14} aria-hidden="true" />
          <span title="连接、同步或快照刷新失败，按数据源去重">仅看异常</span>
          <span className="bi-num">{issues.any}</span>
        </Button>
        {filtered && (
          <Button className="bi-src-reset" size="sm" variant="ghost" onPress={reset}>
            重置
          </Button>
        )}
        <CatalogSwitch
          split={split}
          setSplit={(value) => update({ split: value, selected: active?.key ?? null })}
        />
      </div>
      {error && (
        <p role="alert" className="mb-3 text-sm text-danger">
          {error}
        </p>
      )}
      {notice && notice.key === selected && !shown.some((r) => r.key === notice.key) && (
        <p role="status" className="mb-3 text-sm">
          {notice.name} · {notice.text}
        </p>
      )}
      {!rows ? (
        !error && (
          <p role="status" className="flex gap-2 text-sm">
            <Spinner size="sm" />
            加载中…
          </p>
        )
      ) : !shown.length ? (
        <EmptyState
          icon={<Database size={20} aria-hidden="true" />}
          title={
            filtered
              ? '没有符合条件的数据源。'
              : '还没有数据源，点击「新建数据源」接入第一个数据库。'
          }
          action={
            filtered ? (
              <Button size="sm" variant="secondary" onPress={reset}>
                清空筛选
              </Button>
            ) : undefined
          }
        />
      ) : (
        <PagedCatalog
          label="数据源"
          rows={shown}
          selected={selected}
          select={(key) => update({ selected: key })}
          onOpen={onOpen}
          split={split}
          limit={limit}
          setLimit={(size) => update({ limit: size })}
          filterKey={JSON.stringify([q, type, status, usage, issue, sort, descending])}
          describe={() => split}
          headers={
            <>
              {heading('name', '名称')}
              <th scope="col" className="bi-src-type">
                类型
              </th>
              <th scope="col" className="bi-src-address">
                地址 / 文件
              </th>
              <th scope="col" className="bi-src-status">
                状态
              </th>
              {heading('tables', '表', 'bi-src-tables')}
              {heading('usageCount', '引用', 'bi-src-used')}
              {heading('test', '最近检查', 'bi-src-check')}
              {heading('sync', '同步 / 刷新', 'bi-src-sync')}
            </>
          }
          cells={(s, button, id) => {
            const Icon = s.connector ? Globe : s.type === 'FILE' ? FileSpreadsheet : Database
            return (
              <>
                <td>
                  <div className="bi-entry-content">
                    {split && (
                      <span className="bi-metric-sign">
                        <Icon size={16} aria-hidden="true" />
                      </span>
                    )}
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-1.5">
                        {button}
                        {s.builtIn && <span className="bi-metric-status">内置</span>}
                      </div>
                      {split && (
                        <div
                          className="mt-0.5 truncate text-xs text-muted"
                          id={id}
                          title={s.typeLabel}
                        >
                          {s.typeLabel} · {s.lastSync ? s.lastSync.tables + ' 张表' : '未同步'} ·{' '}
                          {s.usageCount} 引用
                        </div>
                      )}
                    </div>
                    {split && <SourceState source={s} split />}
                  </div>
                </td>
                {!split && <SourceCells source={s} />}
              </>
            )
          }}
          preview={(s) => (
            <SourcePreview
              key={s.key}
              source={s}
              notice={notice?.key === s.key ? notice : undefined}
              busy={pending?.key === s.key ? pending.action : undefined}
              blocked={!!pending || refreshing}
              onRun={(action) => {
                update({ selected: s.key })
                void run(s, action)
              }}
              onOpen={(panel) => onOpen(s.key, panel)}
              onModel={onModel && s.status === 'OK' ? (table) => onModel(s.key, table) : undefined}
            />
          )}
        />
      )}
    </>
  )
}
