import { Alert, Button, Spinner } from '@heroui/react'
import { Database, Plus, Search } from 'lucide-react'
import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  STATUS_LABEL,
  formatTime,
  type DataSourceView,
  type SourceStatus,
  type SourceType,
  type TypeView,
} from '../../lib/datasource'
import { BiSelect, EmptyState, PageHeader, PageShell, StatusChip } from '../ui'
import { DataSourceDetail } from './DataSourceDetail'
import { DataSourceForm } from './DataSourceForm'

type Page =
  | { kind: 'list' }
  | { kind: 'create' }
  | { kind: 'detail'; key: string }
  | { kind: 'edit'; source: DataSourceView }

export function StatusBadge({ status }: { status: SourceStatus }) {
  const color = status === 'OK' ? 'success' : status === 'FAILED' ? 'danger' : 'warning'
  return (
    <StatusChip color={color} className={`status-${status.toLowerCase()}`}>
      {STATUS_LABEL[status]}
    </StatusChip>
  )
}

/** Data source management: list, create, detail and edit pages. */
export function DataSourcesView({
  open,
  onModel,
}: {
  /** A data source to show at once, e.g. from a message about it. */
  open?: string | null
  onModel?: (dataSource: string, table: string) => void
}) {
  const [page, setPage] = useState<Page>(open ? { kind: 'detail', key: open } : { kind: 'list' })
  const [types, setTypes] = useState<TypeView[]>([])
  const [forbidden, setForbidden] = useState(false)

  useEffect(() => {
    api.dataSources.types().then(setTypes, (e: unknown) => {
      if (e instanceof ApiError && e.status === 403) setForbidden(true)
    })
  }, [])

  if (forbidden) {
    return (
      <PageShell className="datasources">
        <PageHeader title="数据源" />
        <Alert status="warning" role="alert">
          <Alert.Content>
            <Alert.Description>
              只有数据管理员和平台管理员可以管理数据源。如需接入新的数据，请联系数据管理员。
            </Alert.Description>
          </Alert.Content>
        </Alert>
      </PageShell>
    )
  }
  return (
    <PageShell className="datasources">
      {page.kind === 'list' && (
        <DataSourceList
          types={types}
          onCreate={() => setPage({ kind: 'create' })}
          onOpen={(key) => setPage({ kind: 'detail', key })}
        />
      )}
      {page.kind === 'create' && (
        <DataSourceForm
          types={types}
          onCancel={() => setPage({ kind: 'list' })}
          onSaved={(s) => setPage({ kind: 'detail', key: s.key })}
        />
      )}
      {page.kind === 'edit' && (
        <DataSourceForm
          types={types}
          editing={page.source}
          onCancel={() => setPage({ kind: 'detail', key: page.source.key })}
          onSaved={(s) => setPage({ kind: 'detail', key: s.key })}
        />
      )}
      {page.kind === 'detail' && (
        <DataSourceDetail
          sourceKey={page.key}
          onBack={() => setPage({ kind: 'list' })}
          onEdit={(source) => setPage({ kind: 'edit', source })}
          onDeleted={() => setPage({ kind: 'list' })}
          onModel={onModel}
        />
      )}
    </PageShell>
  )
}

function DataSourceList({
  types,
  onCreate,
  onOpen,
}: {
  types: TypeView[]
  onCreate: () => void
  onOpen: (key: string) => void
}) {
  const [sources, setSources] = useState<DataSourceView[] | null>(null)
  const [q, setQ] = useState('')
  const [type, setType] = useState<SourceType | ''>('')
  const [status, setStatus] = useState<SourceStatus | ''>('')
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.dataSources.list({ q, type, status }).then(
      (s) => {
        setError(null)
        setSources(s)
      },
      (e: Error) => setError(e.message),
    )
  }, [q, type, status])

  return (
    <>
      <PageHeader
        title="数据源"
        subtitle="接入数据库后，平台以只读方式读取表结构与数据；数据集与指标建立在数据源之上。"
        actions={
          <Button
            type="button"
            variant="primary"
            size="sm"
            className="primary gap-1.5"
            onPress={onCreate}
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>新建数据源</span>
          </Button>
        }
      />

      <div className="filters mb-4 flex flex-wrap items-center gap-2.5">
        <div className="relative min-w-[220px] flex-1 sm:max-w-xs">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索数据源"
            placeholder="按名称、标识或地址搜索"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            className="bi-input w-full py-1.5 pr-3 pl-9"
          />
        </div>
        <BiSelect
          aria-label="类型"
          value={type}
          onChange={(e) => setType(e.target.value as SourceType | '')}
        >
          <option value="">全部类型</option>
          {types
            .filter((t) => t.available)
            .map((t) => (
              <option key={t.type} value={t.type}>
                {t.label}
              </option>
            ))}
        </BiSelect>
        <BiSelect
          aria-label="状态"
          value={status}
          onChange={(e) => setStatus(e.target.value as SourceStatus | '')}
        >
          <option value="">全部状态</option>
          {(Object.keys(STATUS_LABEL) as SourceStatus[]).map((s) => (
            <option key={s} value={s}>
              {STATUS_LABEL[s]}
            </option>
          ))}
        </BiSelect>
      </div>

      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {sources === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {sources?.length === 0 && (
        <EmptyState
          icon={<Database className="h-5 w-5" aria-hidden="true" />}
          title={
            q || type || status
              ? '没有符合条件的数据源。'
              : '还没有数据源，点击「新建数据源」接入第一个数据库。'
          }
        />
      )}
      {sources && sources.length > 0 && (
        <div className="bi-table-wrap">
          <table aria-label="数据源" className="grid">
            <thead>
              <tr>
                <th scope="col">名称</th>
                <th scope="col">类型</th>
                <th scope="col">地址</th>
                <th scope="col">状态</th>
                <th scope="col">表</th>
                <th scope="col">被引用</th>
                <th scope="col">更新</th>
              </tr>
            </thead>
            <tbody>
              {sources.map((s) => (
                <tr key={s.key}>
                  <td>
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                        onClick={() => onOpen(s.key)}
                      >
                        {s.name}
                      </button>
                      {s.builtIn && <StatusChip>内置</StatusChip>}
                    </div>
                    <div className="muted mono mt-0.5 text-xs text-muted">{s.key}</div>
                  </td>
                  <td className="text-sm text-foreground">{s.typeLabel}</td>
                  <td className="mono text-xs text-muted">{s.address}</td>
                  <td>
                    <StatusBadge status={s.status} />
                    {s.type !== 'FILE' && s.lastTest && (
                      <div className="muted bi-num mt-0.5 text-xs text-muted">
                        检查于 {formatTime(s.lastTest.testedAt)}
                      </div>
                    )}
                  </td>
                  <td className="bi-num text-sm">{s.lastSync ? s.lastSync.tables : '—'}</td>
                  <td className="bi-num text-sm">{s.usageCount}</td>
                  <td className="bi-num text-xs text-muted">
                    {formatTime(s.updatedAt)}
                    <div className="muted">{s.updatedBy}</div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  )
}
