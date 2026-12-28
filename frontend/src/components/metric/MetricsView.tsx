import { Alert, Button, Spinner } from '@heroui/react'
import {
  BookOpen,
  Box,
  ChevronDown,
  Columns2,
  Ellipsis,
  FunctionSquare,
  Plug,
  Plus,
  Search,
  TableProperties,
  Tags,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { domainsOf, filterCatalog, type MetricEntry } from '../../lib/metrics'
import type { Catalog } from '../../lib/types'
import { BiSelect, EmptyState, PageHeader, PageShell, ActionMenu, BiDialog } from '../ui'
import { AtomicDialog } from './AtomicDialog'
import { CompositeDialog } from './CompositeDialog'
import { McpAccess } from './McpAccess'
import type { Matches } from '../../lib/intelligence'
import { CatalogResults } from './CatalogResults'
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
  const [split, setSplit] = useState(true)
  const [selected, select] = useState<string | null>(open ?? null)
  const [limit, setLimit] = useState(0)
  const [status, setStatus] = useState('')
  const [sort, setSort] = useState(0)
  const [panel, setPanel] = useState<'dimensions' | 'mcp' | null>(null)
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
    let live = true
    api.metrics.list().then(
      (result) => {
        if (live) setRows(result)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    api.catalog().then(
      (result) => {
        if (live) setCatalog(result)
      },
      () => {
        if (live) setCatalog(null)
      },
    )
    api.metrics.reviews().then(
      (r) => {
        if (!live) return
        setSteward(true)
        setReviews(r.length)
      },
      () => {
        if (live) setSteward(false)
      },
    )
    return () => {
      live = false
    }
  }, [revision])

  if (page) {
    return (
      <PageShell className="datasources">
        <MetricDetailPage
          key={page}
          metricKey={page}
          onBack={() => {
            setRows(null)
            setError(null)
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
  const filtered = filterCatalog(rows ?? [], ranked ? '' : q, domain, type).filter((m) => {
    if (status === 'offline') return m.offline
    if (status === 'active') return !!m.currentCaliber && !m.offline
    return !status || m.pending === status
  })
  const byKey = new Map(filtered.map((m) => [m.key, m]))
  const reasons = new Map(match?.result?.items.map((m) => [m.key, m.reason]))
  const shown = ranked
    ? (match?.result?.items ?? []).flatMap((x) => byKey.get(x.key) ?? [])
    : filtered
  if (!ranked && sort) shown.sort((a, b) => sort * a.name.localeCompare(b.name, 'zh-CN'))
  const reset = () => {
    setQ('')
    setSemantic(false)
    setDomain('')
    setType('')
    setStatus('')
    select(null)
  }
  return (
    <PageShell className="datasources catalog bi-metric-catalog">
      <PageHeader
        title="指标目录"
        badges={rows && <span className="bi-metric-status bi-num">{rows.length}</span>}
        subtitle={
          steward && reviews > 0 ? `${reviews} 个口径变更待评审，见「口径治理」。` : undefined
        }
        actions={
          <>
            {catalog && (
              <Button size="sm" variant="secondary" onPress={() => setPanel('dimensions')}>
                <Tags size={15} aria-hidden="true" />
                维度目录
              </Button>
            )}
            {steward && (
              <ActionMenu
                label="新建指标"
                actions={[
                  { label: '新建原子指标', icon: Box, onSelect: () => setCreating('atomic') },
                  {
                    label: '新建复合指标',
                    icon: FunctionSquare,
                    onSelect: () => setCreating('composite'),
                  },
                ]}
              >
                <Plus size={15} aria-hidden="true" />
                新建指标
                <ChevronDown size={14} aria-hidden="true" />
              </ActionMenu>
            )}
            <ActionMenu
              label="更多目录操作"
              iconOnly
              actions={[
                { label: '通过 MCP 连接外部助手', icon: Plug, onSelect: () => setPanel('mcp') },
              ]}
            >
              <Ellipsis size={17} aria-hidden="true" />
            </ActionMenu>
          </>
        }
      />
      <div className="filters bi-inline-row bi-catalog-tools">
        <div className="bi-metric-search relative">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索指标"
            placeholder="搜索指标名称、标识、同义词"
            value={q}
            onChange={(e) => {
              setQ(e.target.value)
              select(null)
            }}
            className="bi-input bi-input-sm w-full pr-3 pl-9"
          />
        </div>
        <Button
          size="sm"
          aria-pressed={semantic}
          variant={semantic ? 'primary' : 'secondary'}
          onPress={() => {
            setSemantic(!semantic)
            select(null)
          }}
        >
          语义检索
        </Button>
        <BiSelect
          size="sm"
          aria-label="域"
          value={domain}
          onChange={(e) => {
            setDomain(e.target.value)
            select(null)
          }}
        >
          <option value="">全部业务域</option>
          {domainsOf(rows ?? []).map((d) => (
            <option key={d.key} value={d.key}>
              {d.name}
            </option>
          ))}
        </BiSelect>
        <BiSelect
          size="sm"
          aria-label="类型"
          value={type}
          onChange={(e) => {
            setType(e.target.value)
            select(null)
          }}
        >
          <option value="">全部类型</option>
          <option value="atomic">原子</option>
          <option value="composite">复合</option>
        </BiSelect>
        <BiSelect
          size="sm"
          aria-label="状态"
          value={status}
          onChange={(e) => {
            setStatus(e.target.value)
            select(null)
          }}
        >
          <option value="">全部状态</option>
          <option value="active">已生效</option>
          <option value="review">待评审</option>
          <option value="draft">有草稿</option>
          <option value="offline">已下线</option>
        </BiSelect>
        {(q || domain || type || status || semantic) && (
          <Button size="sm" variant="ghost" onPress={reset}>
            重置
          </Button>
        )}
        <div role="group" aria-label="目录视图" className="bi-metric-switch">
          <button
            type="button"
            className="bi-view-button"
            aria-pressed={split}
            onClick={() => setSplit(true)}
          >
            <Columns2 size={15} aria-hidden="true" />
            分栏查阅
          </button>
          <button
            type="button"
            className="bi-view-button"
            aria-pressed={!split}
            onClick={() => setSplit(false)}
          >
            <TableProperties size={15} aria-hidden="true" />
            紧凑表格
          </button>
        </div>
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
      {rows && (!ranked || match?.result) && shown.length === 0 && (
        <EmptyState
          icon={<BookOpen className="h-5 w-5" aria-hidden="true" />}
          title="没有符合条件的指标。"
        />
      )}

      {shown.length > 0 && (
        <CatalogResults
          filterKey={JSON.stringify([q, domain, type, status, semantic, sort])}
          rows={shown}
          reasons={reasons}
          split={split}
          selected={selected}
          select={select}
          onOpen={setPage}
          limit={limit}
          setLimit={setLimit}
          sort={sort}
          onSort={() => setSort(sort === 0 ? 1 : sort === 1 ? -1 : 0)}
          ranked={ranked}
        />
      )}
      {panel === 'dimensions' && catalog && (
        <BiDialog title="维度目录" onClose={() => setPanel(null)}>
          {!catalog.dimensions.length && <p>暂无可用维度。</p>}
          <dl className="bi-metric-props">
            {catalog.dimensions.map((d) => (
              <div key={d.key}>
                <dt>{d.name}</dt>
                <dd>
                  {d.values.slice(0, 12).join('、') || '—'}
                  {d.values.length > 12 ? ' 等' : ''}
                </dd>
              </div>
            ))}
          </dl>
        </BiDialog>
      )}
      {panel === 'mcp' && (
        <BiDialog title="通过 MCP 连接外部助手" onClose={() => setPanel(null)}>
          <McpAccess />
        </BiDialog>
      )}

      {creating === 'atomic' && (
        <AtomicDialog
          onCreated={(key) => {
            setCreating(null)
            select(key)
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
            setCreating(null)
            select(key)
            setRevision((r) => r + 1)
            setPage(key)
          }}
          onClose={() => setCreating(null)}
        />
      )}
    </PageShell>
  )
}
