import { Alert, Button, Spinner } from '@heroui/react'
import {
  ArrowDown,
  ArrowUp,
  ChevronsUpDown,
  Database,
  Network,
  Ellipsis,
  Layers,
  Plus,
  Scale,
  Search,
  TriangleAlert,
} from 'lucide-react'
import { useEffect, useMemo, useState, type Dispatch, type SetStateAction } from 'react'
import { api } from '../../lib/api'
import { STATUS_LABEL, type DatasetSummary, type Options } from '../../lib/dataset'
import {
  catalogDatasets,
  datasetThrough,
  filterDatasets,
  freshnessLabels,
  initialDatasetCatalog,
  sourceChoices,
  type CatalogDataset,
  type DatasetCatalogState,
  type DatasetSort,
} from '../../lib/datasetCatalog'
import { formatTime } from '../../lib/datasource'
import type { DatasetFreshness } from '../../lib/freshness'
import type { QualitySummary } from '../../lib/quality'
import { ActionMenu, BiSelect, EmptyState, PageHeader } from '../ui'
import { CatalogSwitch, PagedCatalog } from '../ui/PagedCatalog'
import { DatasetPreview } from './DatasetPreview'

interface ListProps {
  options: Options
  state: DatasetCatalogState
  setState: Dispatch<SetStateAction<DatasetCatalogState>>
  onOpen: (key: string) => void
  onCreate: () => void
  onModeling: () => void
  onOntology: () => void
  onReconcile: () => void
}

function useDatasetRows(options: Options) {
  const [rows, setRows] = useState<DatasetSummary[]>()
  const [freshness, setFreshness] = useState<DatasetFreshness[] | null>()
  const [quality, setQuality] = useState<QualitySummary[] | null>()
  const [error, setError] = useState('')
  useEffect(() => {
    let live = true
    api.datasets.list().then(
      (r) => {
        if (live) setRows(r)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    api.freshness.list().then(
      (r) => {
        if (live) setFreshness(r)
      },
      () => {
        if (live) setFreshness(null)
      },
    )
    api.quality.list().then(
      (r) => {
        if (live) setQuality(r)
      },
      () => {
        if (live) setQuality(null)
      },
    )
    return () => {
      live = false
    }
  }, [])
  const datasets = useMemo(
    () => catalogDatasets(rows ?? [], options, freshness ?? [], quality ?? []),
    [rows, options, freshness, quality],
  )
  const missing = [freshness === null ? '数据时效' : '', quality === null ? '质量检查' : '']
    .filter(Boolean)
    .join('、')
  return {
    datasets,
    error,
    missing,
    loading: !rows,
    pending: freshness === undefined || quality === undefined,
  }
}

function RowState({ row, split }: { row: CatalogDataset; split: boolean }) {
  const { status, quality, freshness } = row
  const delayed = freshness?.status === 'LATE'
  const failed = quality?.outcome === 'FAIL'
  if (split && (failed || delayed)) {
    return (
      <span className="bi-ds-issue">
        {delayed && '延迟'}
        {delayed && failed && ' · '}
        {failed && '质量 ' + quality.failing + ' 项'}
      </span>
    )
  }
  return (
    <span className="bi-ds-state" data-status={status} title={STATUS_LABEL[status]}>
      {status === 'CHANGED' ? '有修改' : STATUS_LABEL[status]}
    </span>
  )
}

function DatasetCells({ row }: { row: CatalogDataset }) {
  const f = row.freshness
  const q = row.quality
  const updated = formatTime(row.updatedAt)
  return (
    <>
      <td className="bi-ds-source" title={row.sourceLabel + ' · ' + row.dataSource}>
        <Database size={14} aria-hidden="true" className="mr-1 inline" />
        {row.sourceLabel}
      </td>
      <td className="bi-ds-base mono" title={row.baseTable}>
        {row.baseTable}
      </td>
      <td className="bi-ds-publish">
        <RowState row={row} split={false} />
      </td>
      <td className="bi-ds-through" title={f?.note ?? f?.ruleText ?? f?.statusLabel}>
        {f ? (
          <span className={f.status === 'LATE' ? 'bi-ds-issue' : 'bi-num'}>
            {datasetThrough(f)}
            {f.status === 'LATE' ? ' 延迟' : f.latest && f.status === 'UNKNOWN' ? ' 未知' : ''}
          </span>
        ) : (
          '—'
        )}
      </td>
      <td
        className="bi-ds-quality"
        title={q ? '检查于 ' + formatTime(q.checkedAt) : '暂无检查记录'}
      >
        {q?.outcome === 'FAIL' ? (
          <span className="bi-ds-issue">
            <TriangleAlert size={13} aria-hidden="true" />
            {q.failing} 项未通过
          </span>
        ) : q?.outcome === 'PASS' ? (
          '通过'
        ) : q ? (
          '未知'
        ) : (
          '—'
        )}
      </td>
      <td className="bi-ds-number bi-num">{row.fields}</td>
      <td className="bi-ds-number bi-num">{row.metrics}</td>
      <td
        className="bi-ds-update bi-num"
        title={[updated, row.updatedBy].filter(Boolean).join(' · ')}
      >
        {row.updatedAt ? updated.slice(5) : '—'}
      </td>
    </>
  )
}

export function DatasetList({
  options,
  state,
  setState,
  onCreate,
  onModeling,
  onOntology,
  onOpen,
  onReconcile,
}: ListProps) {
  const { datasets, error, missing, loading, pending } = useDatasetRows(options)
  const { q, source, status, freshness, attention, split, selected, limit, sort, descending } =
    state
  const { shown, counts, issues } = filterDatasets(datasets, state)
  const sources = useMemo(() => sourceChoices(datasets), [datasets])
  const update = (change: Partial<DatasetCatalogState>) =>
    setState((prev) => ({ ...prev, ...change }))
  const filter = (change: Partial<DatasetCatalogState>) => update({ ...change, selected: null })
  const reset = () => setState({ ...initialDatasetCatalog, split, limit })
  const hasFilter = !!(q || source || status || freshness || attention)
  const order = (key: DatasetSort, label: string, className?: string) => {
    const current = sort === key
    const Sort = current ? (descending ? ArrowDown : ArrowUp) : ChevronsUpDown
    return (
      <th
        className={className}
        scope="col"
        aria-sort={current ? (descending ? 'descending' : 'ascending') : 'none'}
      >
        <button
          type="button"
          className="bi-sort-button"
          onClick={() =>
            filter({ sort: current && descending ? null : key, descending: current && !descending })
          }
        >
          {label}
          <Sort size={13} aria-hidden="true" />
        </button>
      </th>
    )
  }
  const waiting = loading || (pending && (attention || !!freshness))
  return (
    <>
      <PageHeader
        title="数据集"
        badges={!loading && <span className="bi-metric-status bi-num">{datasets.length}</span>}
        actions={
          <>
            <Button variant="outline" size="sm" onPress={onOntology}>
              业务对象
            </Button>
            <Button variant="primary" size="sm" className="primary gap-1.5" onPress={onCreate}>
              <Plus size={15} aria-hidden="true" />
              新建数据集
            </Button>
            <ActionMenu
              label="更多数据集操作"
              iconOnly
              actions={[
                { label: '整库建模', icon: Network, onSelect: onModeling },
                { label: '财务对账', icon: Scale, onSelect: onReconcile },
              ]}
            >
              <Ellipsis size={17} aria-hidden="true" />
            </ActionMenu>
          </>
        }
      />
      <div className="filters bi-inline-row bi-catalog-tools">
        <div className="relative bi-metric-search">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索数据集"
            placeholder="按名称、标识或主表搜索"
            className="bi-input bi-input-sm w-full pr-2 pl-9"
            value={q}
            onChange={(e) => filter({ q: e.target.value })}
          />
        </div>
        <BiSelect
          size="sm"
          aria-label="数据源"
          title={sources.find((s) => s.key === source)?.label}
          value={source}
          onChange={(e) => filter({ source: e.target.value })}
        >
          <option value="">全部数据源</option>
          {source && !sources.some((s) => s.key === source) && (
            <option value={source}>{source}（0）</option>
          )}
          {sources.map(({ key, label }) => (
            <option key={key} value={key}>
              {label}（{counts.get(key) ?? 0}）
            </option>
          ))}
        </BiSelect>
        <BiSelect
          size="sm"
          aria-label="状态"
          value={status}
          onChange={(e) => filter({ status: e.target.value as DatasetCatalogState['status'] })}
        >
          <option value="">全部状态</option>
          {Object.entries(STATUS_LABEL).map(([key, label]) => (
            <option key={key} value={key}>
              {key === 'CHANGED' ? '有未发布修改' : label}
            </option>
          ))}
        </BiSelect>
        <BiSelect
          size="sm"
          aria-label="数据时效"
          value={freshness}
          onChange={(e) =>
            filter({ freshness: e.target.value as DatasetCatalogState['freshness'] })
          }
        >
          <option value="">全部时效</option>
          {Object.entries(freshnessLabels).map(([key, label]) => (
            <option key={key} value={key}>
              {label}
            </option>
          ))}
        </BiSelect>
        <Button
          size="sm"
          variant={attention ? 'primary' : 'outline'}
          aria-pressed={attention}
          className="bi-ds-attention"
          onPress={() => filter({ attention: !attention })}
        >
          <TriangleAlert size={14} aria-hidden="true" />
          <span title="发布失败、数据延迟或质量检查未通过，按数据集去重">仅看异常</span>
          <span className="bi-num">{pending || loading ? '…' : issues}</span>
        </Button>
        {hasFilter && (
          <Button size="sm" variant="ghost" className="bi-ds-reset" onPress={reset}>
            重置
          </Button>
        )}
        <CatalogSwitch
          split={split}
          setSplit={(value) =>
            update({ split: value, selected: selected ?? shown[0]?.key ?? null })
          }
        />
      </div>
      {missing && (
        <p role="alert" className="mb-3 text-sm text-muted">
          {missing}加载失败，异常统计可能不完整。请刷新后重试。
        </p>
      )}
      {error ? (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      ) : waiting ? (
        <p role="status" className="flex gap-2 text-sm">
          <Spinner size="sm" />
          加载中…
        </p>
      ) : !shown.length ? (
        <EmptyState
          icon={<Layers size={20} aria-hidden="true" />}
          title={
            hasFilter
              ? '没有符合条件的数据集。'
              : '还没有数据集，点击「新建数据集」从一张表开始建模。'
          }
          action={
            hasFilter ? (
              <Button size="sm" variant="secondary" onPress={reset}>
                清空筛选
              </Button>
            ) : undefined
          }
        />
      ) : (
        <PagedCatalog
          label="数据集"
          rows={shown}
          split={split}
          selected={selected}
          select={(key) => update({ selected: key })}
          limit={limit}
          setLimit={(size) => update({ limit: size })}
          onOpen={onOpen}
          filterKey={JSON.stringify([q, source, status, freshness, attention, sort, descending])}
          describe={() => split}
          preview={(row) => (
            <DatasetPreview
              key={row.key}
              row={row}
              options={options}
              onOpen={() => onOpen(row.key)}
            />
          )}
          headers={
            <>
              {order('name', '数据集名称')}
              <th scope="col" className="bi-ds-source">
                数据源
              </th>
              <th scope="col" className="bi-ds-base">
                主表
              </th>
              <th scope="col" className="bi-ds-publish">
                发布状态
              </th>
              {order('latest', '数据截至', 'bi-ds-through')}
              <th scope="col" className="bi-ds-quality">
                质量
              </th>
              <th scope="col" className="bi-ds-number">
                字段
              </th>
              <th scope="col" className="bi-ds-number">
                指标
              </th>
              {order('updatedAt', '模型更新', 'bi-ds-update')}
            </>
          }
          cells={(row, button, id) => (
            <>
              <td>
                <div className="bi-entry-content">
                  {split && (
                    <span className="bi-metric-sign">
                      <Layers size={16} aria-hidden="true" />
                    </span>
                  )}
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center">{button}</div>
                    {split && (
                      <div id={id} className="mt-0.5 truncate text-xs text-muted">
                        {row.sourceLabel} · {row.fields} 字段 · {row.metrics} 指标
                      </div>
                    )}
                  </div>
                  {split && <RowState row={row} split />}
                </div>
              </td>
              {!split && <DatasetCells row={row} />}
            </>
          )}
        />
      )}
    </>
  )
}
