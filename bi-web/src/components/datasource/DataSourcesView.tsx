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
import { DataSourceDetail } from './DataSourceDetail'
import { DataSourceForm } from './DataSourceForm'

type Page =
  | { kind: 'list' }
  | { kind: 'create' }
  | { kind: 'detail'; key: string }
  | { kind: 'edit'; source: DataSourceView }

export function StatusBadge({ status }: { status: SourceStatus }) {
  return <span className={`badge status-${status.toLowerCase()}`}>{STATUS_LABEL[status]}</span>
}

/** Data source management: list, create, detail and edit pages. */
export function DataSourcesView({
  onModel,
}: {
  onModel?: (dataSource: string, table: string) => void
}) {
  const [page, setPage] = useState<Page>({ kind: 'list' })
  const [types, setTypes] = useState<TypeView[]>([])
  const [forbidden, setForbidden] = useState(false)

  useEffect(() => {
    api.dataSources.types().then(setTypes, (e: unknown) => {
      if (e instanceof ApiError && e.status === 403) setForbidden(true)
    })
  }, [])

  if (forbidden) {
    return (
      <main className="datasources">
        <h2>数据源</h2>
        <p role="alert">
          只有数据管理员和平台管理员可以管理数据源。如需接入新的数据，请联系数据管理员。
        </p>
      </main>
    )
  }
  return (
    <main className="datasources">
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
    </main>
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
      <div className="page-head">
        <h2>数据源</h2>
        <button type="button" className="primary" onClick={onCreate}>
          新建数据源
        </button>
      </div>
      <p className="muted">
        接入数据库后，平台以只读方式读取表结构与数据；数据集与指标建立在数据源之上。
      </p>
      <div className="filters">
        <input
          type="search"
          aria-label="搜索数据源"
          placeholder="按名称、标识或地址搜索"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        <select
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
        </select>
        <select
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
        </select>
      </div>
      {error && <p role="alert">{error}</p>}
      {sources === null && !error && <p role="status">加载中…</p>}
      {sources?.length === 0 && (
        <p className="empty">
          {q || type || status
            ? '没有符合条件的数据源。'
            : '还没有数据源，点击「新建数据源」接入第一个数据库。'}
        </p>
      )}
      {sources && sources.length > 0 && (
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
                  <button type="button" className="link" onClick={() => onOpen(s.key)}>
                    {s.name}
                  </button>
                  {s.builtIn && <span className="badge">内置</span>}
                  <div className="muted mono">{s.key}</div>
                </td>
                <td>{s.typeLabel}</td>
                <td className="mono">{s.address}</td>
                <td>
                  <StatusBadge status={s.status} />
                </td>
                <td>{s.lastSync ? s.lastSync.tables : '—'}</td>
                <td>{s.usageCount}</td>
                <td>
                  {formatTime(s.updatedAt)}
                  <div className="muted">{s.updatedBy}</div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  )
}
