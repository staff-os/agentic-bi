import { Alert, Spinner } from '@heroui/react'
import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import type { DataSourceView, TypeView } from '../../lib/datasource'
import { initialSourceCatalog } from '../../lib/sourceCatalog'
import { SourceCatalog, type SourcePanel } from './SourceCatalog'
import { PageHeader, PageShell } from '../ui'
import { DataSourceDetail } from './DataSourceDetail'
import { DataSourceForm } from './DataSourceForm'

type Page =
  | { kind: 'list' }
  | { kind: 'create' }
  | { kind: 'detail'; key: string; panel?: SourcePanel }
  | { kind: 'edit'; source: DataSourceView }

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
  const [catalog, setCatalog] = useState({ ...initialSourceCatalog, selected: open ?? null })
  const [types, setTypes] = useState<TypeView[]>()
  const [error, setError] = useState('')
  const [forbidden, setForbidden] = useState(false)

  useEffect(() => {
    api.dataSources.types().then(setTypes, (e: unknown) => {
      if (e instanceof ApiError && e.status === 403) setForbidden(true)
      else setError(e instanceof Error ? e.message : String(e))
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
  if (!types)
    return (
      <PageShell className="datasources">
        {error ? (
          <p role="alert">{error}</p>
        ) : (
          <p className="flex items-center gap-2 text-sm" role="status">
            <Spinner size="sm" />
            加载中…
          </p>
        )}
      </PageShell>
    )
  return (
    <PageShell
      className={
        page.kind === 'list' ? 'datasources bi-metric-catalog bi-source-catalog' : 'datasources'
      }
    >
      {page.kind === 'list' && (
        <SourceCatalog
          state={catalog}
          setState={setCatalog}
          onModel={onModel}
          types={types}
          onCreate={() => setPage({ kind: 'create' })}
          onOpen={(key, panel) => setPage({ kind: 'detail', key, panel })}
        />
      )}
      {page.kind === 'create' && (
        <DataSourceForm
          types={types}
          onCancel={() => setPage({ kind: 'list' })}
          onSaved={(s) => {
            setCatalog({ ...initialSourceCatalog, split: catalog.split, selected: s.key })
            setPage({ kind: 'detail', key: s.key })
          }}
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
          key={page.key}
          sourceKey={page.key}
          initialPanel={page.panel}
          onBack={() => setPage({ kind: 'list' })}
          onEdit={(source) => setPage({ kind: 'edit', source })}
          onDeleted={() => setPage({ kind: 'list' })}
          onModel={onModel}
        />
      )}
    </PageShell>
  )
}
