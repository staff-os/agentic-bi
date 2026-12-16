import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  STATUS_LABEL,
  type DatasetStatus,
  type DatasetSummary,
  type Options,
} from '../../lib/dataset'
import { formatTime } from '../../lib/datasource'
import { shortDay, statusTone, type DatasetFreshness } from '../../lib/freshness'
import { DatasetCreate } from './DatasetCreate'
import { DatasetEditor } from './DatasetEditor'

type Page = { kind: 'list' } | { kind: 'create' } | { kind: 'edit'; key: string }

export function DatasetStatusBadge({ status }: { status: DatasetStatus }) {
  return <span className={`badge ds-${status.toLowerCase()}`}>{STATUS_LABEL[status]}</span>
}

/** Datasets: list, create and the modeling editor. */
export function DatasetsView({
  onAsk,
  preset,
  open,
}: {
  onAsk: (question: string) => void
  /** Opens the create form on this source and table (from a data source's table detail). */
  preset?: { dataSource: string; table: string } | null
  /** Opens this dataset's editor (from a message about it). */
  open?: string | null
}) {
  const [page, setPage] = useState<Page>(
    preset ? { kind: 'create' } : open ? { kind: 'edit', key: open } : { kind: 'list' },
  )
  const [options, setOptions] = useState<Options | null>(null)
  const [forbidden, setForbidden] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    api.datasets.options().then(setOptions, (e: unknown) => {
      if (e instanceof ApiError && e.status === 403) setForbidden(true)
      else setError(e instanceof Error ? e.message : String(e))
    })
  }, [revision])

  if (forbidden) {
    return (
      <main className="datasources">
        <h2>数据集</h2>
        <p role="alert">
          只有数据管理员和平台管理员可以建模数据集。如需新增指标或维度，请联系数据管理员。
        </p>
      </main>
    )
  }
  return (
    <main className="datasources">
      {error && <p role="alert">{error}</p>}
      {page.kind === 'list' && (
        <DatasetList
          onCreate={() => setPage({ kind: 'create' })}
          onOpen={(key) => setPage({ kind: 'edit', key })}
        />
      )}
      {page.kind === 'create' && options && (
        <DatasetCreate
          options={options}
          preset={preset ?? null}
          onCancel={() => setPage({ kind: 'list' })}
          onCreated={(key) => setPage({ kind: 'edit', key })}
        />
      )}
      {page.kind === 'edit' && options && (
        <DatasetEditor
          datasetKey={page.key}
          options={options}
          onBack={() => {
            setRevision((r) => r + 1)
            setPage({ kind: 'list' })
          }}
          onPublished={() => setRevision((r) => r + 1)}
          onAsk={onAsk}
        />
      )}
    </main>
  )
}

function DatasetList({
  onCreate,
  onOpen,
}: {
  onCreate: () => void
  onOpen: (key: string) => void
}) {
  const [datasets, setDatasets] = useState<DatasetSummary[] | null>(null)
  const [q, setQ] = useState('')
  const [status, setStatus] = useState<DatasetStatus | ''>('')
  const [error, setError] = useState<string | null>(null)
  const [freshness, setFreshness] = useState<Map<string, DatasetFreshness>>(new Map())

  useEffect(() => {
    api.datasets.list().then(setDatasets, (e: Error) => setError(e.message))
    api.freshness.list().then(
      (list) => setFreshness(new Map(list.map((f) => [f.dataset, f]))),
      () => setFreshness(new Map()),
    )
  }, [])

  const needle = q.trim().toLowerCase()
  const shown = (datasets ?? []).filter(
    (d) =>
      (!status || d.status === status) &&
      (!needle ||
        d.name.toLowerCase().includes(needle) ||
        d.key.includes(needle) ||
        d.baseTable.toLowerCase().includes(needle)),
  )
  return (
    <>
      <div className="page-head">
        <h2>数据集</h2>
        <button type="button" className="primary" onClick={onCreate}>
          新建数据集
        </button>
      </div>
      <p className="muted">
        数据集把数据源中的一张事实表和若干维表组织起来，定义字段、维度和指标；发布后即可在问数和指标目录中使用。
      </p>
      <div className="filters">
        <input
          type="search"
          aria-label="搜索数据集"
          placeholder="按名称、标识或表名搜索"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        <select
          aria-label="状态"
          value={status}
          onChange={(e) => setStatus(e.target.value as DatasetStatus | '')}
        >
          <option value="">全部状态</option>
          {(Object.keys(STATUS_LABEL) as DatasetStatus[]).map((s) => (
            <option key={s} value={s}>
              {STATUS_LABEL[s]}
            </option>
          ))}
        </select>
      </div>
      {error && <p role="alert">{error}</p>}
      {datasets === null && !error && <p role="status">加载中…</p>}
      {datasets && shown.length === 0 && (
        <p className="empty">
          {q || status
            ? '没有符合条件的数据集。'
            : '还没有数据集，点击「新建数据集」从一张表开始建模。'}
        </p>
      )}
      {shown.length > 0 && (
        <table aria-label="数据集" className="grid">
          <thead>
            <tr>
              <th scope="col">名称</th>
              <th scope="col">数据源 · 主表</th>
              <th scope="col">状态</th>
              <th scope="col">数据截至</th>
              <th scope="col">字段</th>
              <th scope="col">指标</th>
              <th scope="col">更新</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((d) => (
              <tr key={d.key}>
                <td>
                  <button type="button" className="link" onClick={() => onOpen(d.key)}>
                    {d.name}
                  </button>
                  <div className="muted mono">{d.key}</div>
                </td>
                <td className="mono">
                  {d.dataSource} · {d.baseTable}
                </td>
                <td>
                  <DatasetStatusBadge status={d.status} />
                </td>
                <td>
                  <FreshnessCell f={freshness.get(d.key)} />
                </td>
                <td>{d.fields}</td>
                <td>{d.metrics}</td>
                <td>
                  {formatTime(d.updatedAt)}
                  <div className="muted">{d.updatedBy}</div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  )
}

function FreshnessCell({ f }: { f: DatasetFreshness | undefined }) {
  if (!f) return <span className="muted">—</span>
  return (
    <span title={f.note ?? f.ruleText ?? undefined}>
      {shortDay(f.latest)}
      {(f.status === 'LATE' || f.status === 'UNKNOWN') && (
        <span className={`badge status-${statusTone(f.status)}`}>{f.statusLabel}</span>
      )}
    </span>
  )
}
