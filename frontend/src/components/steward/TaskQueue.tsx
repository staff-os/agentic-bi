import { Button } from '@heroui/react'
import {
  ArrowLeft,
  BookOpen,
  ChartNoAxesCombined,
  ChevronRight,
  Inbox,
  Sparkles,
} from 'lucide-react'
import { useCallback, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import type { Workspace } from '../../lib/hints'
import { percent, type CaliberReview } from '../../lib/metrics'
import { kinds, type Filter, type Task } from '../../lib/steward'
import { Progress } from '../metric/Governance'
import { ReviewPanel } from '../metric/ReviewPanel'
import { HintGovernance } from '../HintGovernance'
import { BiSelect } from '../ui'
import { CardDetail, cardStatus } from './CardDetail'
import { useResource } from './useResource'

const symbols = { 指标变更: ChartNoAxesCombined, 概念提案: BookOpen, 对话沉淀: Sparkles }
function label(t: Task) {
  if (t.kind === '指标变更') return '评审「' + t.review.metricName + '」v' + t.review.version
  if (t.kind === '概念提案') return '审批「' + t.title + '」'
  return '查看沉淀「' + t.title + '」'
}
function action(t: Task) {
  return t.kind === '指标变更'
    ? '评审'
    : t.kind === '概念提案'
      ? '审批'
      : t.card.status === 'PENDING'
        ? '确认'
        : '查看'
}
type QueueProps = {
  tasks: Task[]
  filter: Filter
  onFilter: (filter: Filter) => void
  selected?: Task
  onSelect: (item: Task) => void
  history: boolean
  ready: boolean
}
export function TaskQueue({
  tasks,
  filter,
  onFilter,
  selected,
  onSelect,
  history,
  ready,
}: QueueProps) {
  const rows = tasks.filter((t) => filter === '全部' || t.kind === filter)
  const title = history ? '沉淀记录' : selected ? '待处理' : '待处理事项'
  return (
    <section className="bi-steward-box bi-task-queue" aria-label={title}>
      <div className="bi-queue-head">
        <h3>
          <Inbox size={17} aria-hidden />
          {title}
          <span className="bi-num">{rows.length}</span>
        </h3>
        {!history &&
          (selected ? (
            <BiSelect
              aria-label="筛选事项"
              value={filter}
              onChange={(e) => onFilter(e.target.value as Filter)}
            >
              {kinds.map((k) => (
                <option key={k} value={k}>
                  {k === '全部' ? '全部类型' : k}
                </option>
              ))}
            </BiSelect>
          ) : (
            <div className="bi-queue-filters">
              {kinds.map((k) => (
                <button
                  key={k}
                  type="button"
                  className="bi-filter-button"
                  aria-pressed={k === filter}
                  onClick={() => onFilter(k)}
                >
                  {k}{' '}
                  <span className="bi-num">
                    {k === '全部' ? tasks.length : tasks.filter((t) => t.kind === k).length}
                  </span>
                </button>
              ))}
            </div>
          ))}
      </div>
      <div className="bi-task-list">
        {(history || ready || filter !== '全部') && !rows.length && (
          <p className="m-0 p-5 text-sm text-muted">
            {history ? '暂无沉淀记录。' : '暂无此类待办。'}
          </p>
        )}
        {rows.map((t) => {
          const Icon = symbols[t.kind]
          const time = t.time ? formatTime(t.time) : ''
          return (
            <button
              type="button"
              className="bi-task-button"
              key={t.id}
              aria-pressed={selected ? selected.id === t.id : undefined}
              onClick={() => onSelect(t)}
            >
              {!selected && (
                <span className="bi-task-icon">
                  <Icon size={18} aria-hidden />
                </span>
              )}
              <span className="flex min-w-0 flex-1 flex-col gap-1">
                {selected && (
                  <span className="bi-num flex flex-wrap items-center justify-between gap-1 text-xs text-muted">
                    <span className="flex items-center gap-2">
                      <Icon size={15} aria-hidden />
                      {t.kind}
                    </span>
                    {time}
                  </span>
                )}
                <strong>
                  <span className="sr-only">{label(t)}</span>
                  <span aria-hidden>{t.title}</span>
                  {t.kind === '指标变更' && t.review.newMetric && ' · 新指标'}
                  {history && t.kind === '对话沉淀' && (
                    <span className="ml-2 text-xs font-normal text-muted">
                      {cardStatus[t.card.status] ?? t.card.status}
                    </span>
                  )}
                </strong>
                {!selected && t.kind === '指标变更' && t.review.reason && (
                  <span className="line-clamp-2 text-sm text-muted">{t.review.reason}</span>
                )}
                <span className="text-xs text-muted">
                  {!selected && t.kind + ' · '}
                  {t.author}
                  {!selected && time && ' · ' + time}
                  {t.kind === '指标变更' && t.card && ' · 来自对话沉淀'}
                </span>
              </span>
              {!selected && (
                <span className="flex items-center gap-1 text-xs">
                  {action(t)}
                  <ChevronRight size={15} aria-hidden />
                </span>
              )}
            </button>
          )
        })}
      </div>
    </section>
  )
}

type DetailProps = {
  task: Task
  user?: string
  w?: Workspace
  refresh: () => Promise<void>
  onOpenMetric?: (key: string) => void
  onDone: (message: string) => void
  onCard: () => void
}
function MetricReview({
  review,
  onOpenMetric,
  onDone,
}: { review: CaliberReview } & Pick<DetailProps, 'onOpenMetric' | 'onDone'>) {
  const read = useCallback(() => api.metrics.get(review.metric), [review.metric])
  const { data, error } = useResource(read)
  const version = data?.versions.find(
    (v) =>
      v.caliberId === review.caliberId && v.version === review.version && v.status === 'review',
  )
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="bi-num text-xs text-muted">试算最大变化 {percent(review.maxChange)}</span>
        {onOpenMetric && (
          <Button size="sm" variant="ghost" onPress={() => onOpenMetric(review.metric)}>
            查看指标详情
          </Button>
        )}
      </div>
      {error ? (
        <p role="alert">{error}</p>
      ) : !data ? (
        <p role="status">正在读取口径…</p>
      ) : !version ? (
        <p role="alert">此版本已不在评审中，请刷新待办。</p>
      ) : (
        <>
          {(!data.editor || !data.actions.review) && (
            <div className="flex flex-col gap-2">
              <h3>
                {review.metricName} v{review.version}
              </h3>
              <p>{review.reason}</p>
              <p>{review.diff.join('；')}</p>
              <p className="text-muted">{data.actions.note || '当前账号无法审批此版本。'}</p>
            </div>
          )}
          {data.editor && (
            <Progress metric={data.key} version={version.version}>
              {data.actions.review && (
                <ReviewPanel compare detail={data} version={version} onDecided={onDone} />
              )}
            </Progress>
          )}
        </>
      )}
    </>
  )
}

function ProposalReview({
  id,
  w,
  refresh,
  onDone,
}: { id: string; w: Workspace } & Pick<DetailProps, 'refresh' | 'onDone'>) {
  const read = useCallback(async () => {
    const p = await api.hints.detail(id)
    const run = p.runId ? await api.hints.run(p.runId) : undefined
    return { kind: 'proposal' as const, p, run }
  }, [id])
  const { data, error } = useResource(read)
  if (error) return <p role="alert">{error}</p>
  if (!data) return <p role="status">正在读取提案和回放结果…</p>
  return <HintGovernance w={w} inline={data} refresh={refresh} onDone={onDone} />
}

export function TaskDetail({ task, user, w, refresh, onOpenMetric, onDone, onCard }: DetailProps) {
  const [source, setSource] = useState(false)
  if (task.kind === '概念提案')
    return w && <ProposalReview id={task.proposal.id} w={w} refresh={refresh} onDone={onDone} />
  if (task.kind === '对话沉淀')
    return <CardDetail card={task.card} user={user} onChanged={onCard} />
  return (
    <>
      {task.card && (
        <Button
          variant="secondary"
          size="sm"
          className="self-start"
          onPress={() => setSource(!source)}
        >
          {source ? (
            <>
              <ArrowLeft size={14} aria-hidden />
              返回指标评审
            </>
          ) : (
            '查看沉淀卡片'
          )}
        </Button>
      )}
      {source && task.card ? (
        <CardDetail card={task.card} user={user} onChanged={onCard} />
      ) : (
        <MetricReview review={task.review} onOpenMetric={onOpenMetric} onDone={onDone} />
      )}
    </>
  )
}
