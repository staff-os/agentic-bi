import { Button } from '@heroui/react'
import { RefreshCw, Search } from 'lucide-react'
import { lazy, Suspense, useState } from 'react'
import { validId } from '../../lib/diagnostics'
import { RecordView } from '../chat/Diagnostics'
import { BiSelect, PageHeader, PageShell } from '../ui'
import { OperationOverview } from './OperationOverview'
import { DataHealth } from './DataHealth'
import { ModelOperations } from './ModelOperations'
import { TaskDelivery } from './TaskDelivery'

const ReleasePanel = lazy(() => import('./ReleasePanel').then((m) => ({ default: m.ReleasePanel })))
const CostBudget = lazy(() => import('./CostBudget').then((m) => ({ default: m.CostBudget })))
const ResourceFairness = lazy(() =>
  import('./ResourceFairness').then((m) => ({ default: m.ResourceFairness })),
)
const tabs = [
  '运行总览',
  '问数复核',
  '模型运行',
  '数据健康',
  '任务投递',
  '成本预算',
  '查询资源',
  '发布对照',
] as const
type Tab = (typeof tabs)[number]

function Lookup() {
  const [query, setQuery] = useState('')
  const [id, setId] = useState('')
  const [error, setError] = useState(false)
  const [revision, setRevision] = useState(0)
  return (
    <div className="min-w-0 flex-1">
      <form
        className="flex min-w-0 flex-wrap items-center gap-2"
        onSubmit={(event) => {
          event.preventDefault()
          const value = query.trim().toLowerCase()
          if (!validId(value)) {
            setError(true)
            return
          }
          setId(value)
          setRevision((n) => n + 1)
        }}
      >
        <div className="relative min-w-32 flex-1 sm:max-w-[375px]">
          <Search
            className="pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="text"
            className="bi-input-sm w-full pl-8!"
            aria-label="诊断编号"
            maxLength={64}
            autoComplete="off"
            placeholder="输入诊断编号查看处理过程"
            value={query}
            aria-invalid={error}
            onChange={(e) => {
              setQuery(e.target.value)
              setId('')
              setError(false)
            }}
          />
        </div>
        <Button type="submit" variant="secondary" size="sm" isDisabled={!query.trim()}>
          查诊断
        </Button>
        {id && (
          <Button
            size="sm"
            variant="ghost"
            onPress={() => {
              setId('')
              setQuery('')
            }}
          >
            收起
          </Button>
        )}
      </form>
      {error && (
        <p role="alert" className="mt-2 text-xs text-danger">
          请输入完整的诊断编号
        </p>
      )}
      {id && (
        <section
          aria-label="处理过程"
          className="mt-3 max-w-[720px] rounded-xl border border-separator bg-surface p-4"
        >
          <RecordView key={revision} id={id} />
        </section>
      )}
    </div>
  )
}

export function DiagnosticsView() {
  const [tab, setTab] = useState<Tab>('运行总览')
  const [hours, setHours] = useState(24)
  const [revision, refresh] = useState(0)
  const props = { hours, revision }
  const windowed = tab !== '成本预算' && tab !== '查询资源'
  return (
    <PageShell ariaLabel="运行诊断" className="text-sm">
      <PageHeader
        title="运行诊断"
        className="max-sm:flex-col max-sm:gap-2"
        subtitle="按本企业的实际记录统计。通过诊断编号查看单次处理过程。"
        actions={
          <>
            {windowed && (
              <BiSelect
                aria-label="统计时段"
                size="sm"
                value={hours}
                onChange={(e) => setHours(Number(e.target.value))}
              >
                <option value={24}>近 24 小时</option>
                <option value={72}>近 3 天</option>
                <option value={168}>近 7 天</option>
              </BiSelect>
            )}
            <Button variant="secondary" size="sm" onPress={() => refresh((n) => n + 1)}>
              <RefreshCw className="size-4" aria-hidden="true" />
              刷新数据
            </Button>
          </>
        }
      />
      <div className="mb-5 flex flex-wrap items-start justify-between gap-x-6 gap-y-3">
        <nav aria-label="诊断范围" className="flex max-w-full flex-wrap gap-x-2 gap-y-1 sm:gap-x-4">
          {tabs.map((t) => (
            <button
              key={t}
              type="button"
              aria-current={tab === t ? 'page' : undefined}
              className={`shrink-0 cursor-pointer border-0 border-b-2 bg-transparent px-0.5 py-2 text-xs sm:text-sm focus-visible:outline-2 focus-visible:-outline-offset-2 ${tab === t ? 'border-foreground font-semibold text-foreground' : 'border-transparent text-muted hover:text-foreground'}`}
              onClick={() => setTab(t)}
            >
              {t}
            </button>
          ))}
        </nav>
        <div className="w-full min-w-0 lg:w-[340px]">
          <Lookup />
        </div>
      </div>
      {tab === '运行总览' || tab === '问数复核' ? (
        <OperationOverview key={tab + hours} {...props} review={tab === '问数复核'} />
      ) : null}
      {tab === '模型运行' && <ModelOperations {...props} />}
      {tab === '数据健康' && <DataHealth {...props} />}
      {tab === '任务投递' && <TaskDelivery {...props} />}
      <Suspense fallback={<span role="status">正在读取监控信息…</span>}>
        {tab === '成本预算' && <CostBudget revision={revision} />}
        {tab === '查询资源' && <ResourceFairness revision={revision} />}
        {tab === '发布对照' && <ReleasePanel {...props} />}
      </Suspense>
    </PageShell>
  )
}
