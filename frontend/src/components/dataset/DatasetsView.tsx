import { Alert, Button, Spinner } from '@heroui/react'
import { Layers, Plus, Search } from 'lucide-react'
import { useEffect, useState, lazy, Suspense } from 'react'
import { ApiError, api } from '../../lib/api'
import {
  STATUS_LABEL,
  type DatasetStatus,
  type DatasetSummary,
  type Options,
} from '../../lib/dataset'
import { formatTime } from '../../lib/datasource'
import { throughText, statusTone, type DatasetFreshness } from '../../lib/freshness'
import { BiSelect, EmptyState, PageHeader, PageShell, StatusChip } from '../ui'
import { DatasetCreate } from './DatasetCreate'
import { DatasetEditor } from './DatasetEditor'
import { OntologyCatalog } from './OntologyCatalog'

const ReconciliationPage = lazy(() => import('./ReconciliationPage'))
type Page =
  | { kind: 'reconcile' }
  | { kind: 'list' }
  | { kind: 'ontology' }
  | { kind: 'create' }
  | { kind: 'edit'; key: string }

export function DatasetStatusBadge({ status }: { status: DatasetStatus }) {
  const color = status === 'PUBLISHED' ? 'success' : status === 'DRAFT' ? 'warning' : 'default'
  return (
    <StatusChip color={color} className={`ds-${status.toLowerCase()}`}>
      {STATUS_LABEL[status]}
    </StatusChip>
  )
}

/** Datasets: list, create and the modeling editor. */
export function DatasetsView({
  user,
  roles = [],
  onAsk,
  preset,
  open,
}: {
  user: string
  roles?: string[]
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

  const reconcile = () => setPage({ kind: 'reconcile' })
  if (page.kind === 'reconcile')
    return (
      <PageShell className="datasources">
        <Suspense fallback={<p role="status">正在读取对账目录…</p>}>
          <ReconciliationPage user={user} back={() => setPage({ kind: 'list' })} />
        </Suspense>
      </PageShell>
    )
  if (forbidden) {
    return (
      <PageShell className="datasources">
        <PageHeader
          title="数据集"
          actions={
            roles.some((r) => ['reconciliation', 'finance_reviewer'].includes(r)) ? (
              <Button size="sm" variant="outline" onPress={reconcile}>
                财务对账
              </Button>
            ) : undefined
          }
        />
        <Alert status="warning" role="alert">
          <Alert.Content>
            <Alert.Description>
              只有数据管理员和平台管理员可以建模数据集。如需新增指标或维度，请联系数据管理员。
            </Alert.Description>
          </Alert.Content>
        </Alert>
      </PageShell>
    )
  }
  return (
    <PageShell className="datasources">
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {page.kind === 'list' && (
        <DatasetList
          onCreate={() => setPage({ kind: 'create' })}
          onReconcile={reconcile}
          onOntology={options ? () => setPage({ kind: 'ontology' }) : undefined}
          onOpen={(key) => setPage({ kind: 'edit', key })}
        />
      )}
      {page.kind === 'ontology' && (
        <OntologyCatalog user={user} onBack={() => setPage({ kind: 'list' })} />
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
    </PageShell>
  )
}

function DatasetList({
  onCreate,
  onOntology,
  onReconcile,
  onOpen,
}: {
  onCreate: () => void
  onReconcile: () => void
  onOntology: (() => void) | undefined
  onOpen: (key: string) => void
}) {
  const [datasets, setDatasets] = useState<DatasetSummary[] | null>(null)
  const [q, setQ] = useState('')
  const [status, setStatus] = useState<DatasetStatus | ''>('')
  const [error, setError] = useState<string | null>(null)
  const [freshness, setFreshness] = useState<Map<string, DatasetFreshness>>(new Map())
  const [failing, setFailing] = useState<Map<string, number>>(new Map())

  useEffect(() => {
    api.datasets.list().then(setDatasets, (e: Error) => setError(e.message))
    api.freshness.list().then(
      (list) => setFreshness(new Map(list.map((f) => [f.dataset, f]))),
      () => setFreshness(new Map()),
    )
    api.quality.list().then(
      (list) => setFailing(new Map(list.map((x) => [x.dataset, x.failing]))),
      () => setFailing(new Map()),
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
      <PageHeader
        title="数据集"
        subtitle="数据集把数据源中的一张事实表和若干维表组织起来，定义字段、维度和指标；发布后即可在问数和指标目录中使用。"
        actions={
          <>
            {onOntology && (
              <Button type="button" variant="outline" size="sm" onPress={onOntology}>
                业务对象
              </Button>
            )}
            <Button
              type="button"
              variant="primary"
              size="sm"
              className="primary gap-1.5"
              onPress={onCreate}
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              <span>新建数据集</span>
            </Button>
          </>
        }
      />

      <div className="filters mb-4 flex flex-wrap items-center gap-2.5">
        <Button size="sm" variant="outline" onPress={onReconcile}>
          财务对账
        </Button>
        <div className="relative min-w-[220px] flex-1 sm:max-w-xs">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索数据集"
            placeholder="按名称、标识或表名搜索"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            className="bi-input w-full py-1.5 pr-3 pl-9"
          />
        </div>
        <BiSelect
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
        </BiSelect>
      </div>

      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {datasets === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {datasets && shown.length === 0 && (
        <EmptyState
          icon={<Layers className="h-5 w-5" aria-hidden="true" />}
          title={
            q || status
              ? '没有符合条件的数据集。'
              : '还没有数据集，点击「新建数据集」从一张表开始建模。'
          }
        />
      )}
      {shown.length > 0 && (
        <div className="bi-table-wrap">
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
                    <button
                      type="button"
                      className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                      onClick={() => onOpen(d.key)}
                    >
                      {d.name}
                    </button>
                    <div className="muted mono mt-0.5 text-xs text-muted">{d.key}</div>
                  </td>
                  <td className="mono text-xs text-muted">
                    {d.dataSource} · {d.baseTable}
                  </td>
                  <td>
                    <DatasetStatusBadge status={d.status} />
                  </td>
                  <td>
                    <FreshnessCell f={freshness.get(d.key)} />
                    {(failing.get(d.key) ?? 0) > 0 && (
                      <StatusChip color="warning" className="status-bad">
                        质量 {failing.get(d.key)} 项未通过
                      </StatusChip>
                    )}
                  </td>
                  <td className="bi-num text-sm">{d.fields}</td>
                  <td className="bi-num text-sm">{d.metrics}</td>
                  <td className="bi-num text-xs text-muted">
                    {formatTime(d.updatedAt)}
                    <div className="muted">{d.updatedBy}</div>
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

function FreshnessCell({ f }: { f: DatasetFreshness | undefined }) {
  if (!f) return <span className="muted text-xs text-muted">—</span>
  return (
    <span
      className="bi-num inline-flex items-center gap-1.5 text-xs"
      title={f.note ?? f.ruleText ?? undefined}
    >
      <span>{throughText(f)}</span>
      {(f.status === 'LATE' || f.status === 'UNKNOWN') && (
        <StatusChip
          color={f.status === 'LATE' ? 'warning' : 'default'}
          className={`status-${statusTone(f.status)}`}
        >
          {f.statusLabel}
        </StatusChip>
      )}
    </span>
  )
}
