import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  TYPE_LABEL,
  catalogStatus,
  domainsOf,
  filterCatalog,
  versionOf,
  type MetricEntry,
} from '../../lib/metrics'
import type { Catalog } from '../../lib/types'
import { CompositeDialog } from './CompositeDialog'
import { MetricDetailPage } from './MetricDetailPage'

/** 指标目录: the catalog of metrics and dimensions, each metric's page, and new composites. */
export function MetricsView({
  open,
  onOpenDashboard,
  onOpenItem,
  onAsk,
}: {
  /** Opens this metric's page first (from a message about it). */
  open?: string | null
  onOpenDashboard: (id: string) => void
  onOpenItem: (id: string) => void
  onAsk: (question: string) => void
}) {
  const [page, setPage] = useState<string | null>(open ?? null)
  const [rows, setRows] = useState<MetricEntry[] | null>(null)
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [steward, setSteward] = useState(false)
  const [reviews, setReviews] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const [q, setQ] = useState('')
  const [domain, setDomain] = useState('')
  const [type, setType] = useState('')
  const [creating, setCreating] = useState(false)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    api.metrics.list().then(setRows, (e: Error) => setError(e.message))
    api.catalog().then(setCatalog, () => setCatalog(null))
    api.metrics.reviews().then(
      (r) => {
        setSteward(true)
        setReviews(r.length)
      },
      () => setSteward(false),
    )
  }, [revision])

  if (page) {
    return (
      <main className="datasources">
        <MetricDetailPage
          key={page}
          metricKey={page}
          onBack={() => {
            setPage(null)
            setRevision((r) => r + 1)
          }}
          onOpenMetric={setPage}
          onOpenDashboard={onOpenDashboard}
          onOpenItem={onOpenItem}
          onAsk={onAsk}
        />
      </main>
    )
  }
  const shown = filterCatalog(rows ?? [], q, domain, type)
  return (
    <main className="datasources catalog">
      <div className="page-head">
        <h2>指标目录</h2>
        {steward && (
          <button type="button" className="primary" onClick={() => setCreating(true)}>
            + 新建复合指标
          </button>
        )}
      </div>
      <p className="muted">
        每个指标的定义、来源和口径版本。点击指标查看详情
        {steward &&
          '；数据管理员可以在详情中修改口径，修改经另一位数据管理员或平台管理员评审后生效'}
        。{steward && reviews > 0 && ` 当前有 ${reviews} 个口径变更待评审，见「口径治理」。`}
      </p>
      <div className="filters">
        <input
          type="search"
          aria-label="搜索指标"
          placeholder="搜索指标名称、标识、同义词"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        <select aria-label="域" value={domain} onChange={(e) => setDomain(e.target.value)}>
          <option value="">全部域</option>
          {domainsOf(rows ?? []).map((d) => (
            <option key={d.key} value={d.key}>
              {d.name}
            </option>
          ))}
        </select>
        <select aria-label="类型" value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">全部类型</option>
          <option value="atomic">原子</option>
          <option value="composite">复合</option>
        </select>
      </div>
      {error && <p role="alert">{error}</p>}
      {rows === null && !error && <p role="status">加载中…</p>}
      {rows && shown.length === 0 && <p className="empty">没有符合条件的指标。</p>}
      {shown.length > 0 && (
        <table aria-label="指标" className="grid">
          <thead>
            <tr>
              <th scope="col">指标</th>
              <th scope="col">定义</th>
              <th scope="col">类型</th>
              <th scope="col">单位</th>
              <th scope="col">当前口径</th>
              <th scope="col">状态</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((m) => (
              <tr key={m.key}>
                <td>
                  <button type="button" className="link" onClick={() => setPage(m.key)}>
                    {m.name}
                  </button>
                  <div className="muted mono">{m.key}</div>
                </td>
                <td className="definition-cell">
                  {m.definition || m.description}
                  {m.synonyms.length > 0 && (
                    <div className="muted small">同义词：{m.synonyms.join('、')}</div>
                  )}
                </td>
                <td>{TYPE_LABEL[m.type]}</td>
                <td>{m.unit}</td>
                <td className="mono">{versionOf(m.currentCaliber)}</td>
                <td>
                  {catalogStatus(m) && (
                    <span className={`badge ${m.pending === 'review' ? 'warn-badge' : ''}`}>
                      {catalogStatus(m)}
                    </span>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {catalog && (
        <>
          <h2>维度</h2>
          <ul>
            {catalog.dimensions.map((d) => (
              <li key={d.key}>
                {d.name}：{d.values.slice(0, 12).join('、')}
              </li>
            ))}
          </ul>
        </>
      )}
      {creating && (
        <CompositeDialog
          metrics={(rows ?? [])
            .filter((m) => m.type === 'atomic' && m.currentCaliber)
            .map((m) => ({ key: m.key, name: m.name }))}
          dimensions={(catalog?.dimensions ?? []).map((d) => ({ key: d.key, name: d.name }))}
          onCreated={(key) => {
            setRevision((r) => r + 1)
            setPage(key)
          }}
          onClose={() => setCreating(false)}
        />
      )}
    </main>
  )
}
