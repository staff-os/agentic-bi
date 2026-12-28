import { Button } from '@heroui/react'
import { ArrowUpRight, Database, Table2 } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  CARDINALITY_LABEL,
  JOIN_TYPE_LABEL,
  ROLE_LABEL,
  STATUS_LABEL,
  formula,
  isSqlBase,
  type DatasetSpec,
  type DatasetView,
  type Options,
} from '../../lib/dataset'
import { datasetThrough, type CatalogDataset } from '../../lib/datasetCatalog'
import { formatTime } from '../../lib/datasource'
import { OUTCOMES, type DatasetQuality } from '../../lib/quality'

interface PreviewProps {
  row: CatalogDataset
  options: Options
  onOpen: () => void
}

type Section = 'overview' | 'fields' | 'metrics' | 'health'

/** This component is keyed by dataset. Never probe, execute SQL or sample business data here. */
export function DatasetPreview({ row, options, onOpen }: PreviewProps) {
  const [view, setView] = useState<DatasetView>()
  const [error, setError] = useState('')
  const [attempt, setAttempt] = useState(0)
  const [tab, setTab] = useState<Section>('overview')
  useEffect(() => {
    let live = true
    api.datasets.get(row.key).then(
      (result) => {
        if (live) setView(result)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [row.key, attempt])
  const d = view?.draft
  const fields = d?.fields.filter((f) => !f.hidden) ?? []
  const tabs: [Section, string][] = [
    ['overview', '概览'],
    ['fields', '字段 ' + fields.length],
    ['metrics', '指标 ' + (d?.metrics.length ?? 0)],
    ['health', '更新与质量'],
  ]
  const domain = options.domains.find((item) => item.key === row.domain)?.name || row.domain
  const status = view?.status ?? row.status
  return (
    <section aria-label="数据集预览" className="bi-metric-preview bi-ds-preview">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
            <h3 className="text-xl font-semibold">{d?.name || row.name}</h3>
            <span className="bi-ds-state" data-status={status}>
              {STATUS_LABEL[status]}
            </span>
          </div>
          <p className="mt-1 text-[13px] text-muted">
            <span className="mono">{row.key}</span>
            {domain && ' · ' + domain}
          </p>
        </div>
        <Button size="sm" variant="secondary" onPress={onOpen}>
          {(view?.readOnly ?? row.status === 'CODE') ? '查看模型' : '进入建模'}
          <ArrowUpRight aria-hidden="true" size={15} />
        </Button>
      </div>
      {error ? (
        <div className="mt-4">
          <p role="alert">{error}</p>
          <Button
            variant="secondary"
            size="sm"
            onPress={() => {
              setError('')
              setAttempt((n) => n + 1)
            }}
          >
            重试
          </Button>
        </div>
      ) : !view || !d ? (
        <p className="my-4 text-muted" role="status">
          加载中…
        </p>
      ) : (
        <>
          <div className="bi-metric-tabs" role="group" aria-label="预览内容">
            {tabs.map(([key, title]) => (
              <button
                type="button"
                key={key}
                aria-pressed={tab === key}
                onClick={(e) => {
                  setTab(key)
                  e.currentTarget.closest('section')?.scrollTo(0, 0)
                }}
              >
                {title}
              </button>
            ))}
          </div>
          {status === 'CHANGED' && (
            <p className="bi-ds-note">
              表关系、字段与指标来自当前草稿。时效和质量对应已发布的第 {view.publishedVersion} 版。
            </p>
          )}
          {status === 'FAILED' && <p className="bi-ds-note">模型未能加载，以下仅展示草稿信息。</p>}
          {tab === 'overview' && <Overview row={row} view={view} onTab={setTab} />}
          {tab === 'fields' &&
            (fields.length ? (
              <table className="bi-ds-inventory" aria-label="数据集字段">
                <thead>
                  <tr>
                    <th>字段名称</th>
                    <th>标识</th>
                    <th>角色</th>
                  </tr>
                </thead>
                <tbody>
                  {fields.map((f) => (
                    <tr key={f.key}>
                      <td>{f.name || f.column || f.key}</td>
                      <td className="mono">{f.key}</td>
                      <td>{ROLE_LABEL[f.role]}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            ) : (
              <p className="text-muted">暂无可见字段。</p>
            ))}
          {tab === 'metrics' &&
            (d.metrics.length ? (
              <table className="bi-ds-inventory" aria-label="数据集指标">
                <thead>
                  <tr>
                    <th>指标名称</th>
                    <th>计算方式与条件</th>
                    <th>单位</th>
                  </tr>
                </thead>
                <tbody>
                  {d.metrics.map((m) => (
                    <tr key={m.key}>
                      <td>
                        {m.name}
                        <div className="mono text-xs text-muted">{m.key}</div>
                      </td>
                      <td>
                        {m.aggregation || m.numerator ? formula(m, d.fields) : m.description || '—'}
                      </td>
                      <td>{m.unit || '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            ) : (
              <p className="text-muted">还没有定义指标。</p>
            ))}
          {tab === 'health' && <Health row={row} view={view} />}
        </>
      )}
    </section>
  )
}

function Relations({ draft }: { draft: DatasetSpec }) {
  const [expanded, setExpanded] = useState(false)
  const [open, setOpen] = useState<string | null>(null)
  const joins = expanded ? draft.joins : draft.joins.slice(0, 3)
  const join = joins.find((j) => j.alias === open)
  return (
    <>
      <div className="bi-ds-title">
        <h4>表关系</h4>
        <span className="text-xs text-muted">1 张主表 · {draft.joins.length} 张维表</span>
      </div>
      <div className="bi-ds-map">
        <div className="bi-ds-fact">
          <span className="flex items-center gap-2 text-xs text-[var(--bi-teal)]">
            <Table2 size={14} aria-hidden="true" />
            主表
          </span>
          <strong>{draft.name}</strong>
          <span className="mono text-xs text-muted">
            {isSqlBase(draft.base) ? '自定义 SQL' : draft.base.table}
          </span>
          {!!draft.segments?.length && (
            <span className="text-xs text-muted">按日期切换 {draft.segments.length} 段</span>
          )}
        </div>
        {joins.length > 0 && (
          <div className="bi-ds-lookups">
            {joins.map((j) => (
              <div key={j.alias} className="bi-ds-lookup">
                <button
                  type="button"
                  className="bi-ds-join-button"
                  aria-expanded={open === j.alias}
                  onClick={() => setOpen(open === j.alias ? null : j.alias)}
                >
                  <Table2 aria-hidden="true" size={14} className="shrink-0 text-[var(--bi-teal)]" />
                  <span>{j.table}</span>
                  <small>{CARDINALITY_LABEL[j.cardinality]}</small>
                </button>
              </div>
            ))}
          </div>
        )}
      </div>
      {join && (
        <div className="bi-ds-note">
          <strong>
            {join.table} · {JOIN_TYPE_LABEL[join.type]} · {CARDINALITY_LABEL[join.cardinality]}
          </strong>
          {join.keys.map((k, i) => (
            <p className="mono" key={i}>
              {draft.base.alias}.{k.baseColumn} = {join.alias}.{k.lookupColumn}
            </p>
          ))}
        </div>
      )}
      {draft.joins.length > 3 && (
        <button
          className="bi-ds-link-button"
          type="button"
          onClick={() => {
            setExpanded(!expanded)
            setOpen(null)
          }}
        >
          {expanded ? '收起维表' : '查看全部 ' + draft.joins.length + ' 张维表'}
        </button>
      )}
    </>
  )
}

function Through({ row }: { row: CatalogDataset }) {
  const f = row.freshness
  if (!f) return <>—</>
  return (
    <>
      {datasetThrough(f, true)}
      {(f.latest || f.status === 'LATE') && (
        <span className={f.status === 'LATE' ? 'bi-ds-issue ml-2' : 'ml-2 text-muted'}>
          {f.statusLabel}
        </span>
      )}
    </>
  )
}

function Overview({
  row,
  view,
  onTab,
}: {
  row: CatalogDataset
  view: DatasetView
  onTab: (tab: Section) => void
}) {
  const d = view.draft
  const q = row.quality
  return (
    <>
      <Relations draft={d} />
      <div className="bi-ds-title">
        <h4>数据集信息</h4>
        <button type="button" className="bi-ds-link-button" onClick={() => onTab('health')}>
          查看更新与质量 →
        </button>
      </div>
      <dl className="bi-metric-props">
        <div>
          <dt>数据源</dt>
          <dd>
            <Database aria-hidden="true" size={14} className="mr-1 inline text-[var(--bi-teal)]" />{' '}
            {row.sourceLabel}
            {row.sourceLabel !== row.dataSource && (
              <span className="mono ml-2 text-muted">{row.dataSource}</span>
            )}
          </dd>
        </div>
        {d.grain && (
          <div>
            <dt>数据粒度</dt>
            <dd>{d.grain}</dd>
          </div>
        )}
        <div>
          <dt>数据截至</dt>
          <dd>
            <Through row={row} />
          </dd>
        </div>
        <div>
          <dt>数据质量</dt>
          <dd>
            {q?.outcome === 'FAIL' ? (
              <span className="bi-ds-issue">{q.failing} 项未通过</span>
            ) : q?.outcome === 'PASS' ? (
              '本次检查通过'
            ) : q ? (
              '无法判断'
            ) : (
              '—'
            )}
          </dd>
        </div>
        <div>
          <dt>模型更新</dt>
          <dd>
            {formatTime(row.updatedAt)} {row.updatedBy}
          </dd>
        </div>
        <div>
          <dt>发布版本</dt>
          <dd>
            {view.readOnly
              ? '由代码管理'
              : view.publishedVersion > 0
                ? '第 ' +
                  view.publishedVersion +
                  ' 版' +
                  (view.publishedAt ? ' · ' + formatTime(view.publishedAt) : '')
                : '尚未发布'}
          </dd>
        </div>
        <div>
          <dt>主要指标</dt>
          <dd className="flex flex-wrap items-center gap-1.5">
            {d.metrics.slice(0, 4).map((m) => (
              <span key={m.key} className="bi-metric-status">
                {m.name}
              </span>
            ))}
            {d.metrics.length > 4 && (
              <button type="button" className="bi-ds-link-button" onClick={() => onTab('metrics')}>
                全部 {d.metrics.length} 项 →
              </button>
            )}
            {!d.metrics.length && '尚未定义'}
          </dd>
        </div>
      </dl>
    </>
  )
}

function Health({ row, view }: { row: CatalogDataset; view: DatasetView }) {
  const f = row.freshness
  const published =
    view.status === 'CODE' || view.status === 'PUBLISHED' || view.status === 'CHANGED'
  const [quality, setQuality] = useState<DatasetQuality>()
  const [error, setError] = useState('')
  useEffect(() => {
    if (!published) return
    let live = true
    api.quality.get(row.key).then(
      (r) => {
        if (live) setQuality(r)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [row.key, published])
  if (!published) return <p>当前模型尚未生效，没有可展示的时效和质量检查结果。</p>
  const result = quality?.result
  return (
    <>
      <h4>数据更新</h4>
      <dl className="bi-metric-props">
        <div>
          <dt>更新要求</dt>
          <dd>{f?.ruleText || f?.rule || '—'}</dd>
        </div>
        <div>
          <dt>数据截至</dt>
          <dd>
            <Through row={row} />
          </dd>
        </div>
        <div>
          <dt>检查时间</dt>
          <dd>{formatTime(f?.checkedAt)}</dd>
        </div>
        {f?.note && (
          <div>
            <dt>说明</dt>
            <dd>{f.note}</dd>
          </div>
        )}
      </dl>
      <div className="bi-ds-title">
        <h4>数据质量</h4>
        {result && quality.rule.enabled && (
          <span className="text-xs text-muted">{formatTime(result.checkedAt)}</span>
        )}
      </div>
      {error ? (
        <p role="alert">{error}</p>
      ) : !quality ? (
        <p role="status">加载中…</p>
      ) : !quality.rule.enabled ? (
        <p>未启用质量检查。</p>
      ) : !result ? (
        <p>暂无检查结果。</p>
      ) : result.error ? (
        <p>检查未完成，{result.error}</p>
      ) : (
        <>
          <p className="mb-2 text-muted">
            检查范围为{result.day ?? '整张表'}，共 {result.rows} 行。
          </p>
          {!result.findings.length && <p>没有可判断的检查项。</p>}
          <dl className="bi-metric-props">
            {result.findings.map((item) => (
              <div key={item.id}>
                <dt>{item.name}</dt>
                <dd>
                  <span className={item.outcome === 'FAIL' ? 'bi-ds-issue' : ''}>
                    {OUTCOMES[item.outcome].label}
                  </span>
                  <span className="ml-2">{item.detail}</span>
                </dd>
              </div>
            ))}
          </dl>
        </>
      )}
    </>
  )
}
