import { Alert, Button, Spinner } from '@heroui/react'
import { DatasetList } from './DatasetList'
import { initialDatasetCatalog } from '../../lib/datasetCatalog'
import { useEffect, useState, lazy, Suspense } from 'react'
import { ApiError, api } from '../../lib/api'
import { STATUS_LABEL, type DatasetStatus, type Options } from '../../lib/dataset'
import { PageHeader, PageShell, StatusChip } from '../ui'
import { DatasetCreate } from './DatasetCreate'
import { DatasetEditor } from './DatasetEditor'
import { OntologyCatalog } from './OntologyCatalog'

const ReconciliationPage = lazy(() => import('./ReconciliationPage'))
const ModelingDesk = lazy(() => import('./ModelingDesk'))
type Page =
  | { kind: 'modeling' }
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
  const [catalog, setCatalog] = useState({ ...initialDatasetCatalog, selected: open ?? null })
  const [options, setOptions] = useState<Options | null>(null)
  const [forbidden, setForbidden] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    let live = true
    api.datasets.options().then(
      (result) => {
        if (live) setOptions(result)
      },
      (e: unknown) => {
        if (!live) return
        if (e instanceof ApiError && e.status === 403) setForbidden(true)
        else setError(e instanceof Error ? e.message : String(e))
      },
    )
    return () => {
      live = false
    }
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
    <PageShell
      className={
        page.kind === 'list' ? 'datasources bi-metric-catalog bi-dataset-catalog' : 'datasources'
      }
    >
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {!options && !error && (
        <p role="status" className="flex items-center gap-2">
          <Spinner size="sm" />
          加载中…
        </p>
      )}
      {page.kind === 'list' && options && (
        <DatasetList
          options={options}
          state={catalog}
          setState={setCatalog}
          onCreate={() => setPage({ kind: 'create' })}
          onReconcile={reconcile}
          onModeling={() => setPage({ kind: 'modeling' })}
          onOntology={() => setPage({ kind: 'ontology' })}
          onOpen={(key) => setPage({ kind: 'edit', key })}
        />
      )}
      {page.kind === 'modeling' && options && (
        <Suspense fallback={<p role="status">读取建模任务…</p>}>
          <ModelingDesk
            key={user}
            options={options}
            initialSource={catalog.source}
            onReconcile={reconcile}
            onBack={() => setPage({ kind: 'list' })}
            onOpen={(key) => {
              setCatalog({ ...initialDatasetCatalog, split: catalog.split, selected: key })
              setPage({ kind: 'edit', key })
            }}
          />
        </Suspense>
      )}
      {page.kind === 'ontology' && (
        <OntologyCatalog user={user} onBack={() => setPage({ kind: 'list' })} />
      )}
      {page.kind === 'create' && options && (
        <DatasetCreate
          options={options}
          preset={preset ?? null}
          onCancel={() => setPage({ kind: 'list' })}
          onCreated={(key) => {
            setCatalog({ ...initialDatasetCatalog, split: catalog.split, selected: key })
            setPage({ kind: 'edit', key })
          }}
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
