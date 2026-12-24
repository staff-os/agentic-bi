import { Alert, Button, Spinner } from '@heroui/react'
import { BookOpen, Plus, Search, Tags } from 'lucide-react'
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
import { BiSelect, EmptyState, PageHeader, PageShell, StatusChip } from '../ui'
import { AtomicDialog } from './AtomicDialog'
import { CompositeDialog } from './CompositeDialog'
import { McpAccess } from './McpAccess'
import type { Matches } from '../../lib/intelligence'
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
  const [revision, setRevision] = useState(0)
  const [q, setQ] = useState('')
  const [semantic, setSemantic] = useState(false)
  const [retrieved, setRetrieved] = useState<{
    q: string
    result?: Matches
    error?: string
  } | null>(null)
  useEffect(() => {
    if (!semantic || !q.trim()) return
    let live = true
    const timer = window.setTimeout(() => {
      api.intelligence.discover(q.trim()).then(
        (result) => {
          if (live) setRetrieved({ q, result })
        },
        (e: Error) => {
          if (live) setRetrieved({ q, error: e.message })
        },
      )
    }, 250)
    return () => {
      live = false
      window.clearTimeout(timer)
    }
  }, [semantic, q, revision])
  const [domain, setDomain] = useState('')
  const [type, setType] = useState('')
  const [creating, setCreating] = useState<'atomic' | 'composite' | null>(null)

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
      <PageShell className="datasources">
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
      </PageShell>
    )
  }

  const ranked = semantic && !!q.trim()
  const match = ranked && retrieved?.q === q ? retrieved : null
  const byKey = new Map(filterCatalog(rows ?? [], '', domain, type).map((row) => [row.key, row]))
  const shown = ranked
    ? (match?.result?.items ?? []).flatMap((x) => {
        const entry = byKey.get(x.key)
        return entry ? [entry] : []
      })
    : filterCatalog(rows ?? [], q, domain, type)
  return (
    <PageShell className="datasources catalog">
      <PageHeader
        title="指标目录"
        subtitle={
          <>
            每个指标的定义、来源和口径版本。点击指标查看详情
            {steward &&
              '；数据管理员可以在详情中修改口径，修改经另一位数据管理员或平台管理员评审后生效'}
            。{steward && reviews > 0 && ` 当前有 ${reviews} 个口径变更待评审，见「口径治理」。`}
          </>
        }
        actions={
          steward && (
            <div className="flex flex-wrap items-center gap-2">
              <Button
                type="button"
                variant="primary"
                size="sm"
                aria-label="+ 新建原子指标"
                className="primary gap-1.5"
                onPress={() => setCreating('atomic')}
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                <span>新建原子指标</span>
              </Button>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                aria-label="+ 新建复合指标"
                className="gap-1.5"
                onPress={() => setCreating('composite')}
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                <span>新建复合指标</span>
              </Button>
            </div>
          )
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
            aria-label="搜索指标"
            placeholder="搜索指标名称、标识、同义词"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            className="bi-input w-full py-1.5 pr-3 pl-9"
          />
        </div>
        <Button
          size="sm"
          aria-pressed={semantic}
          variant={semantic ? 'primary' : 'secondary'}
          onPress={() => setSemantic(!semantic)}
        >
          语义检索
        </Button>
        <BiSelect aria-label="域" value={domain} onChange={(e) => setDomain(e.target.value)}>
          <option value="">全部域</option>
          {domainsOf(rows ?? []).map((d) => (
            <option key={d.key} value={d.key}>
              {d.name}
            </option>
          ))}
        </BiSelect>
        <BiSelect aria-label="类型" value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">全部类型</option>
          <option value="atomic">原子</option>
          <option value="composite">复合</option>
        </BiSelect>
      </div>

      {semantic && (
        <p role="status" className="mb-4 text-xs text-muted">
          {!ranked
            ? '输入业务词，例如销售收入、下单笔数。'
            : (match?.error ??
              (match?.result
                ? '按相关度显示 · ' +
                  match.result.engine +
                  (match.result.degraded ? ' · 外部服务不可用，已使用本地检索' : '')
                : '正在检索…'))}
        </p>
      )}
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {rows === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {rows && shown.length === 0 && (
        <EmptyState
          icon={<BookOpen className="h-5 w-5" aria-hidden="true" />}
          title="没有符合条件的指标。"
        />
      )}

      {shown.length > 0 && (
        <div className="bi-table-wrap">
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
                    <button
                      type="button"
                      className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                      onClick={() => setPage(m.key)}
                    >
                      {m.name}
                    </button>
                    <div className="muted mono mt-0.5 text-xs text-muted">{m.key}</div>
                    {ranked && (
                      <span className="text-xs text-[var(--bi-teal)]">
                        {match?.result?.items.find((x) => x.key === m.key)?.reason}
                      </span>
                    )}
                  </td>
                  <td className="definition-cell max-w-md text-xs leading-relaxed text-foreground">
                    {m.definition || m.description}
                    {m.synonyms.length > 0 && (
                      <div className="muted small mt-0.5 text-[11px] text-muted">
                        同义词：{m.synonyms.join('、')}
                      </div>
                    )}
                  </td>
                  <td>
                    <StatusChip color={m.type === 'composite' ? 'accent' : 'default'}>
                      {TYPE_LABEL[m.type]}
                    </StatusChip>
                  </td>
                  <td className="text-xs text-muted">{m.unit || '—'}</td>
                  <td className="mono text-xs text-muted">{versionOf(m.currentCaliber)}</td>
                  <td>
                    {m.offline && <StatusChip>已下线</StatusChip>}
                    {catalogStatus(m) && (
                      <StatusChip
                        color={m.pending === 'review' ? 'warning' : 'default'}
                        className={m.pending === 'review' ? 'warn-badge' : ''}
                      >
                        {catalogStatus(m)}
                      </StatusChip>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {catalog && (
        <section className="mt-8 rounded-2xl border border-border bg-surface p-5 shadow-xs">
          <h2 className="m-0 mb-3 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground">
            <Tags className="h-4 w-4 text-accent" aria-hidden="true" />
            <span>维度</span>
          </h2>
          <ul className="m-0 grid list-none gap-2 p-0 sm:grid-cols-2">
            {catalog.dimensions.map((d) => (
              <li
                key={d.key}
                className="rounded-xl border border-separator/80 bg-surface-secondary/50 px-3.5 py-2.5 text-xs leading-relaxed text-foreground"
              >
                <span className="font-semibold text-foreground">{d.name}：</span>
                <span className="text-muted">{d.values.slice(0, 12).join('、')}</span>
              </li>
            ))}
          </ul>
        </section>
      )}

      {creating === 'atomic' && (
        <AtomicDialog
          onCreated={(key) => {
            setRevision((r) => r + 1)
            setPage(key)
          }}
          onClose={() => setCreating(null)}
        />
      )}

      {creating === 'composite' && (
        <CompositeDialog
          metrics={(rows ?? [])
            .filter((m) => m.type === 'atomic' && !m.offline && m.currentCaliber)
            .map((m) => ({ key: m.key, name: m.name }))}
          dimensions={(catalog?.dimensions ?? []).map((d) => ({ key: d.key, name: d.name }))}
          onCreated={(key) => {
            setRevision((r) => r + 1)
            setPage(key)
          }}
          onClose={() => setCreating(null)}
        />
      )}
      <McpAccess />
    </PageShell>
  )
}
