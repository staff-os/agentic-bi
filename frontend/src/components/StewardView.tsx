import { Button } from '@heroui/react'
import {
  ArrowLeft,
  ChevronRight,
  CircleCheck,
  History,
  MessageSquareText,
  Plus,
  RefreshCw,
  SlidersHorizontal,
} from 'lucide-react'
import { useState } from 'react'
import { api } from '../lib/api'
import { CAPABILITY, stateName, type Capability } from '../lib/automation'
import { reasonLabel, shortTime } from '../lib/conversation'
import { taskList, type Filter, type Task } from '../lib/steward'
import type { SettlementCard } from '../lib/types'
import { AutomationSettings } from './AutomationSettings'
import { HintGovernance } from './HintGovernance'
import { HolidaySettings } from './HolidaySettings'
import { VerifiedQuestionList } from './VerifiedQuestions'
import { FeedbackList } from './steward/FeedbackList'
import { TaskDetail, TaskQueue } from './steward/TaskQueue'
import { useResource } from './steward/useResource'
import { PageHeader, PageShell } from './ui'
import './steward/steward.css'

type Props = {
  user?: string
  onAsk?: (question: string) => void
  onOpenMetric?: (key: string) => void
  onOpenDataset?: (key: string) => void
}
const sections = [
  '治理待办',
  '业务概念',
  '问数反馈',
  '已验证问句',
  '自动化准入',
  '节假日安排',
] as const
type Section = (typeof sections)[number]
const feedback = () => api.questions.feedback('down', 30)

export function StewardView(props: Props = {}) {
  const cards = useResource(api.cards)
  return (
    <PageShell className="steward">
      {cards.data ? (
        <Workspace {...props} cards={cards.data} refreshCards={cards.reload} />
      ) : (
        <>
          <PageHeader title="口径治理" />
          {cards.error ? (
            <p role="alert">
              {cards.error}{' '}
              <Button variant="secondary" size="sm" onPress={() => void cards.reload()}>
                重试
              </Button>
            </p>
          ) : (
            <p role="status">正在读取治理权限…</p>
          )}
        </>
      )}
    </PageShell>
  )
}

function Workspace({
  cards,
  refreshCards,
  user,
  onAsk,
  onOpenMetric,
  onOpenDataset,
}: Props & { cards: SettlementCard[]; refreshCards: () => Promise<void> }) {
  const reviews = useResource(api.metrics.reviews)
  const hints = useResource(api.hints.workspace)
  const answers = useResource(feedback)
  const automation = useResource(api.automation.get)
  const [page, setPage] = useState<Section>('治理待办')
  const [filter, setFilter] = useState<Filter>('全部')
  const [selection, select] = useState('')
  const [history, showHistory] = useState(false)
  const [create, setCreate] = useState(false)
  const [capability, setCapability] = useState<Capability>()
  const [notice, notify] = useState('')
  const [decided, setDecided] = useState('')
  const [focusFeedback, focus] = useState('')
  const { tasks, history: records } = taskList(cards, reviews.data ?? [], hints.data)
  const items = history ? records : tasks
  const selected = items.find((t) => t.id === selection)
  const ready = !!reviews.data && !!hints.data
  const home = page === '治理待办'
  const empty = ready && !tasks.length && !history
  function go(next: Section) {
    setPage(next)
    setCreate(false)
    focus('')
    setCapability(undefined)
    showHistory(false)
    select('')
    setFilter('全部')
    notify('')
  }
  function update() {
    void refreshCards()
    void reviews.reload()
  }
  function done(message: string) {
    select('')
    notify(message)
    setDecided(selected?.kind === '指标变更' ? selected.review.metric : '')
    if (message) {
      update()
      setFilter('全部')
    }
  }
  function cardChanged(t: Task) {
    if (t.kind === '概念提案' || !t.card) return
    const id = t.card.id
    update()
    showHistory(true)
    setFilter('全部')
    select('card:' + id)
  }
  function refresh() {
    update()
    void hints.reload()
    void answers.reload()
    void automation.reload()
    notify('')
  }
  const feedbackList = (
    <FeedbackList initial={focusFeedback} rows={answers.data} error={answers.error} onAsk={onAsk} />
  )
  return (
    <>
      <PageHeader
        title="口径治理"
        actions={
          <>
            {home && !selected && (
              <Button size="sm" variant="ghost" onPress={refresh}>
                <RefreshCw size={15} aria-hidden />
                刷新
              </Button>
            )}
            {home && !selected && hints.data && (
              <Button
                size="sm"
                variant="primary"
                onPress={() => {
                  go('业务概念')
                  setCreate(true)
                }}
              >
                <Plus size={16} aria-hidden />
                新增概念
              </Button>
            )}
          </>
        }
      />
      <nav aria-label="治理模块" className="bi-steward-tabs">
        {sections.map((s) => (
          <button
            type="button"
            key={s}
            className="bi-section-button"
            aria-current={s === page ? 'page' : undefined}
            onClick={() => go(s)}
          >
            {s}
            {s === '治理待办' && ready && (
              <span className="bi-num" aria-hidden>
                {tasks.length}
              </span>
            )}
          </button>
        ))}
      </nav>
      {notice && (
        <p role="status" className="mb-4 flex items-center gap-2 text-sm">
          <CircleCheck size={16} aria-hidden />
          {notice}
          {decided && onOpenMetric && (
            <Button variant="ghost" size="sm" onPress={() => onOpenMetric(decided)}>
              查看指标详情
            </Button>
          )}
        </p>
      )}
      {(home || page === '业务概念') && hints.error && (
        <p role="alert">
          业务概念加载失败，{hints.error}{' '}
          <Button size="sm" onPress={() => void hints.reload()}>
            重新加载
          </Button>
        </p>
      )}
      {home && (
        <>
          {reviews.error && (
            <p role="alert">
              指标评审加载失败，{reviews.error}{' '}
              <Button size="sm" onPress={() => void reviews.reload()}>
                重新加载
              </Button>
            </p>
          )}
          {!ready && ((!hints.data && !hints.error) || (!reviews.data && !reviews.error)) && (
            <p role="status">正在读取治理待办…</p>
          )}
          <div className="bi-steward-toolbar">
            {selected || history ? (
              <Button size="sm" variant="ghost" onPress={() => go('治理待办')}>
                <ArrowLeft size={15} aria-hidden />
                返回总览
              </Button>
            ) : empty ? (
              <span className="flex items-center gap-2 text-sm">
                <CircleCheck className="text-[var(--bi-teal)]" size={16} aria-hidden />
                暂无待办
              </span>
            ) : null}
            {!history && records.length > 0 && (
              <Button
                size="sm"
                variant="ghost"
                className="ml-auto"
                onPress={() => {
                  setFilter('全部')
                  showHistory(true)
                  select('')
                }}
              >
                <History size={15} aria-hidden />
                沉淀记录 {records.length}
              </Button>
            )}
          </div>
          {empty ? (
            feedbackList
          ) : (
            <div className={selected ? 'bi-steward-split' : 'bi-steward-overview'}>
              <TaskQueue
                tasks={items}
                history={history}
                ready={ready}
                selected={selected}
                filter={filter}
                onFilter={(f) => {
                  setFilter(f)
                  if (selected && f !== '全部' && selected.kind !== f)
                    select(items.find((t) => t.kind === f)?.id ?? '')
                }}
                onSelect={(t) => {
                  select(t.id)
                  notify('')
                }}
              />
              {selected ? (
                <div className="bi-steward-box bi-steward-detail" key={selected.id}>
                  <TaskDetail
                    task={selected}
                    user={user}
                    w={hints.data}
                    refresh={hints.reload}
                    onOpenMetric={onOpenMetric}
                    onDone={done}
                    onCard={() => cardChanged(selected)}
                  />
                </div>
              ) : (
                <div className="flex min-w-0 flex-col gap-4">
                  <section className="bi-steward-box" aria-label="最近反馈">
                    <div className="bi-steward-heading">
                      <h3>
                        <MessageSquareText size={17} aria-hidden />
                        问数反馈
                      </h3>
                      <Button variant="ghost" size="sm" onPress={() => go('问数反馈')}>
                        全部 {answers.data?.length}
                        <ChevronRight size={14} aria-hidden />
                      </Button>
                    </div>
                    {answers.error ? (
                      <p role="alert" className="p-4">
                        {answers.error}
                      </p>
                    ) : !answers.data ? (
                      <p role="status" className="p-4">
                        正在读取反馈…
                      </p>
                    ) : answers.data.length === 0 ? (
                      <p className="m-0 px-5 pb-4 text-sm text-muted">近 30 天没有差评。</p>
                    ) : (
                      <>
                        {answers.data.slice(0, 3).map((f) => (
                          <button
                            type="button"
                            key={f.sessionId + '-' + f.seq}
                            className="bi-preview-button"
                            onClick={() => {
                              go('问数反馈')
                              focus(f.sessionId + '-' + f.seq)
                            }}
                          >
                            <span className="line-clamp-2">{f.question}</span>
                            <span className="bi-num mt-1 flex justify-between gap-2 text-xs text-muted">
                              {reasonLabel(f.reason)}
                              <span>{shortTime(f.updatedAt)}</span>
                            </span>
                          </button>
                        ))}
                        <p className="m-0 border-t border-separator bg-background px-5 py-3 text-xs text-muted">
                          近 30 天差评 · 最近 {Math.min(3, answers.data.length)} 条
                        </p>
                      </>
                    )}
                  </section>
                  <section className="bi-steward-box" aria-label="自动化状态">
                    <div className="bi-steward-heading">
                      <h3>
                        <SlidersHorizontal size={17} aria-hidden />
                        自动化准入
                      </h3>
                    </div>
                    {automation.error && (
                      <p className="p-4" role="alert">
                        {automation.error}
                      </p>
                    )}
                    {automation.data?.capabilities.map((c) => (
                      <button
                        type="button"
                        key={c.capability}
                        className="bi-preview-button"
                        onClick={() => {
                          go('自动化准入')
                          setCapability(c.capability)
                        }}
                      >
                        <span className="flex flex-wrap items-center justify-between gap-1">
                          {CAPABILITY[c.capability].name}
                          <span className="flex items-center gap-1 text-xs text-muted">
                            {stateName(c.capability, c.state)}
                            <ChevronRight size={15} aria-hidden />
                          </span>
                        </span>
                      </button>
                    ))}
                  </section>
                </div>
              )}
            </div>
          )}
        </>
      )}
      {page === '业务概念' && !hints.data && !hints.error && <p role="status">正在读取业务概念…</p>}
      {page === '业务概念' && hints.data && (
        <div className="bi-steward-box p-5">
          <HintGovernance
            w={hints.data}
            refresh={hints.reload}
            startNew={create}
            onOpenMetric={onOpenMetric}
            onOpenDataset={onOpenDataset}
          />
        </div>
      )}
      {page === '问数反馈' && feedbackList}
      {page === '已验证问句' && <VerifiedQuestionList />}
      {page === '自动化准入' && (
        <AutomationSettings initial={capability} onUpdated={() => void automation.reload()} />
      )}
      {page === '节假日安排' && <HolidaySettings />}
    </>
  )
}
