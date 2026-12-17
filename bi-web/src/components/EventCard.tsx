import { useState } from 'react'
import type { SemanticQuery } from '../lib/dashboard'
import { api } from '../lib/api'
import {
  answerExtras,
  bubbleText,
  choiceFor,
  clarifyOptions,
  followUpText,
  REASONS,
  type AskOptions,
} from '../lib/conversation'
import { credibilityLabel } from '../lib/format'
import { answerText, defaultView, sourceNames } from '../lib/workspace'
import type { ChartSpec, QueryResult, Report, Review, SessionEvent, TaskNode } from '../lib/types'
import { Chart } from './Chart'
import { ResultTable } from './ResultTable'
import { AddToDashboardDialog } from './dashboard/AddToDashboardDialog'

const STATUS: Record<string, string> = {
  TODO: '待执行',
  RUNNING: '执行中',
  DONE: '完成',
  FAILED: '失败',
  ABANDONED: '已放弃',
}

/** The plan of a deep analysis; the user confirms it before it runs. */
function PlanCard({
  payload,
  nodes,
  confirmed,
}: {
  payload: Record<string, unknown>
  nodes: TaskNode[]
  confirmed: boolean
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const planId = payload.planId as string
  const confirm = async () => {
    setBusy(true)
    setError(null)
    try {
      await api.confirmPlan(planId, { addDimensions: [], removeNodes: [] })
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }
  return (
    <section className="card plan" aria-label="分析计划">
      <h3>分析计划 · {payload.skill as string}</h3>
      <p>{payload.description as string}</p>
      <ol>
        {nodes.map((n) => (
          <li key={n.id} data-status={n.status}>
            <span>{n.title}</span>
            <span className="status">{STATUS[n.status] ?? n.status}</span>
            {n.summary && <p className="summary">{n.summary}</p>}
          </li>
        ))}
      </ol>
      {!confirmed && (
        <button type="button" onClick={confirm} disabled={busy}>
          确认并执行
        </button>
      )}
      {error && <p role="alert">{error}</p>}
    </section>
  )
}

function ReportCard({ report }: { report: Report }) {
  return (
    <section className="card report" aria-label="分析报告">
      <h3>{report.title}</h3>
      <p className="conclusion">{report.conclusion}</p>
      <ul>
        {report.claims.map((c, i) => (
          <li key={i} data-kind={c.kind}>
            {c.kind === 'INFERENCE' && <span className="tag">推断</span>}
            {c.text}
          </li>
        ))}
      </ul>
    </section>
  )
}

function ReviewCard({ review }: { review: Review }) {
  return (
    <section className="card review" aria-label="审查结论">
      <p>
        审查：<strong>{review.verdict === 'PASS' ? '通过' : '未通过'}</strong>
        ，可信度 <strong>{credibilityLabel(review.credibility)}</strong>，核对数字{' '}
        {review.checkedFigures} 处
      </p>
      {review.issues.length > 0 && (
        <ul>
          {review.issues.map((i, k) => (
            <li key={k}>{i.problem}</li>
          ))}
        </ul>
      )}
    </section>
  )
}

/** Thumbs up or down; a down rating asks why. */
function Feedback({ sessionId, seq }: { sessionId: string; seq: number }) {
  const [rating, setRating] = useState<'up' | 'down' | null>(null)
  const [asking, setAsking] = useState(false)
  const [reason, setReason] = useState<string>('metric')
  const [comment, setComment] = useState('')
  const [done, setDone] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const rate = async (r: 'up' | 'down', extra: { reason?: string; comment?: string } = {}) => {
    setError(null)
    try {
      await api.questions.rate(sessionId, seq, { rating: r, ...extra })
      setRating(r)
      setDone(true)
      setAsking(false)
    } catch (e) {
      setError((e as Error).message)
    }
  }
  return (
    <span className="feedback">
      <button
        type="button"
        aria-label="回答有用"
        aria-pressed={rating === 'up'}
        onClick={() => void rate('up')}
      >
        👍
      </button>
      <button
        type="button"
        aria-label="回答有问题"
        aria-pressed={rating === 'down' || asking}
        onClick={() => {
          setDone(false)
          setAsking(true)
        }}
      >
        👎
      </button>
      {done && <span role="status">已收到反馈</span>}
      {error && <span role="alert">{error}</span>}
      {asking && (
        <form
          className="feedback-form"
          aria-label="反馈问题"
          onSubmit={(e) => {
            e.preventDefault()
            void rate('down', { reason, comment: comment.trim() || undefined })
          }}
        >
          <fieldset>
            <legend>哪里不对？</legend>
            {REASONS.map((r) => (
              <label key={r.value}>
                <input
                  type="radio"
                  name={`reason-${seq}`}
                  value={r.value}
                  checked={reason === r.value}
                  onChange={() => setReason(r.value)}
                />
                {r.label}
              </label>
            ))}
          </fieldset>
          <label>
            补充说明（选填）
            <input value={comment} maxLength={500} onChange={(e) => setComment(e.target.value)} />
          </label>
          <button type="submit">提交</button>
          <button type="button" className="link" onClick={() => setAsking(false)}>
            取消
          </button>
        </form>
      )}
    </span>
  )
}

/**
 * An answer: text, chart and table, the conditions it was understood as (each removable by a
 * follow-up), suggested follow-ups, and actions to add it to a dashboard, save its question and
 * rate it.
 */
function AnswerCard({
  event,
  asked,
  onAsk,
  onSaved,
  savedQuestions,
  canBuildDashboards,
  onOpenDashboard,
  onOpenAnalysis,
  datasetNames,
}: {
  event: SessionEvent
  datasetNames: ReadonlyMap<string, string>
  asked: string
  onAsk: (text: string, opts?: AskOptions) => void
  onSaved?: () => void
  savedQuestions?: ReadonlySet<string>
  canBuildDashboards: boolean
  onOpenDashboard?: (id: string) => void
  /** Opens the answer's query in the analysis workbench. */
  onOpenAnalysis?: (query: SemanticQuery) => void
}) {
  const p = event.payload
  const [adding, setAdding] = useState(false)
  const [added, setAdded] = useState<{ id: string; title: string } | null>(null)
  const [saved, setSaved] = useState(false)
  const [copied, setCopied] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const result = p.result as QueryResult | undefined
  const query = p.query as SemanticQuery | undefined
  const chart = p.chart as ChartSpec | undefined
  const first = defaultView(chart)
  const hasChart = first !== null
  const [view, setView] = useState<'chart' | 'table'>(first ?? 'table')
  const copy = async () => {
    setError(null)
    try {
      await navigator.clipboard.writeText(answerText(p.text as string, result))
      setCopied(true)
    } catch {
      setError('复制失败，请手动选择文字复制')
    }
  }
  const { conditions, followUp, suggestions, standalone } = answerExtras(p)
  const isSaved = saved || (standalone !== null && (savedQuestions?.has(standalone) ?? false))
  const understood = Array.isArray(p.understood) ? (p.understood as string[]) : []
  const source = understood.find((u) => u.startsWith('命中已验证查询') || u.startsWith('由模型'))
  const save = async () => {
    setError(null)
    try {
      await api.questions.save({ sessionId: event.sessionId, seq: event.seq })
      setSaved(true)
      onSaved?.()
    } catch (e) {
      setError((e as Error).message)
    }
  }
  return (
    <section className="answer" aria-label="回答">
      <p className="conclusion">{p.text as string}</p>
      {result && result.lineage.datasets.length > 0 && (
        <p className="source-line">
          数据来源：{sourceNames(result.lineage.datasets, datasetNames)}
        </p>
      )}
      {followUp && (
        <p className="follow-up">
          {followUpText(followUp)}
          {asked && (
            <button type="button" className="link" onClick={() => onAsk(asked, { fresh: true })}>
              不沿用上文
            </button>
          )}
        </p>
      )}
      {conditions.length > 0 ? (
        <div className="conditions">
          <span id={`understood-${event.seq}`}>理解为</span>
          <ul aria-labelledby={`understood-${event.seq}`}>
            {conditions.map((c) => (
              <li key={c.kind + c.label} className={`chip ${c.kind}`}>
                {c.label}
                {c.remove && (
                  <button
                    type="button"
                    aria-label={`去掉「${c.label}」`}
                    title={c.remove}
                    onClick={() => onAsk(c.remove ?? '')}
                  >
                    ✕
                  </button>
                )}
              </li>
            ))}
          </ul>
          {source && <span className="source">{source}</span>}
        </div>
      ) : (
        understood.length > 0 && <p className="understood">理解为：{understood.join('；')}</p>
      )}
      {result && hasChart && (
        <div className="view-switch" role="group" aria-label="展示方式">
          <button type="button" aria-pressed={view === 'chart'} onClick={() => setView('chart')}>
            图表
          </button>
          <button type="button" aria-pressed={view === 'table'} onClick={() => setView('table')}>
            表格
          </button>
        </div>
      )}
      {result && chart && hasChart && view === 'chart' && <Chart spec={chart} result={result} />}
      {result && <ResultTable result={result} rowsHidden={hasChart && view === 'chart'} />}
      {suggestions.length > 0 && (
        <div className="suggestions" role="group" aria-label="你还可以问">
          <span>你还可以问</span>
          {suggestions.map((q) => (
            <button type="button" key={q} onClick={() => onAsk(q)}>
              {q}
            </button>
          ))}
        </div>
      )}
      {result && (
        <div className="answer-actions">
          <Feedback sessionId={event.sessionId} seq={event.seq} />
          <button type="button" onClick={() => void copy()}>
            复制
          </button>
          {query && canBuildDashboards && (
            <button type="button" onClick={() => setAdding(true)}>
              添加到看板
            </button>
          )}
          {query && onOpenAnalysis && (
            <button type="button" onClick={() => onOpenAnalysis(query)}>
              在分析中打开
            </button>
          )}
          {standalone && (
            <button
              type="button"
              aria-pressed={isSaved}
              title={isSaved ? `已在常用问题中：${standalone}` : `将保存为：${standalone}`}
              onClick={() => void save()}
              disabled={isSaved}
            >
              {isSaved ? '★ 已收藏' : '☆ 收藏'}
            </button>
          )}
          {copied && <span role="status">已复制结论和表格</span>}
          {saved && standalone && <span role="status">已加入常用问题：{standalone}</span>}
          {error && <span role="alert">{error}</span>}
          {added && (
            <span role="status">
              已加入「{added.title}」的草稿，发布后其他人可见。
              {onOpenDashboard && (
                <button type="button" className="link" onClick={() => onOpenDashboard(added.id)}>
                  打开看板
                </button>
              )}
            </span>
          )}
        </div>
      )}
      {adding && query && (
        <AddToDashboardDialog
          query={query}
          chart={chart}
          onDone={(id, title) => setAdded({ id, title })}
          onClose={() => setAdding(false)}
        />
      )}
    </section>
  )
}

/** One event of the conversation. Plans are rendered with their latest node states. */
export function EventCard({
  event,
  planNodes,
  planConfirmed,
  turn,
  onAsk,
  onSaved,
  savedQuestions,
  canBuildDashboards = false,
  onOpenDashboard,
  onOpenAnalysis,
  datasetNames = new Map(),
}: {
  event: SessionEvent
  /** Dataset names by key, for an answer's data source line. */
  datasetNames?: ReadonlyMap<string, string>
  planNodes: Record<string, TaskNode[]>
  planConfirmed: Set<string>
  /** The message this answer or clarification answers. */
  turn?: { asked: string; fresh: boolean }
  onAsk: (text: string, opts?: AskOptions) => void
  onSaved?: () => void
  savedQuestions?: ReadonlySet<string>
  canBuildDashboards?: boolean
  onOpenDashboard?: (id: string) => void
  onOpenAnalysis?: (query: SemanticQuery) => void
}) {
  const p = event.payload
  switch (event.type) {
    case 'user_message':
      return <div className="bubble user">{bubbleText(p)}</div>
    case 'answer':
      return (
        <AnswerCard
          event={event}
          asked={turn?.asked ?? ''}
          onAsk={onAsk}
          onSaved={onSaved}
          savedQuestions={savedQuestions}
          canBuildDashboards={canBuildDashboards}
          onOpenDashboard={onOpenDashboard}
          onOpenAnalysis={onOpenAnalysis}
          datasetNames={datasetNames}
        />
      )
    case 'out_of_scope':
      return (
        <section className="card out-of-scope" aria-label="不在所选数据中">
          <p>{p.text as string}</p>
          <button
            type="button"
            onClick={() => onAsk(p.question as string, { datasets: [], fresh: turn?.fresh })}
          >
            取消限定后重问
          </button>
        </section>
      )
    case 'clarification':
      return (
        <section className="card clarify" aria-label="需要澄清">
          <p>{p.question as string}</p>
          {clarifyOptions(p).map((o) => (
            <button
              type="button"
              key={o.value}
              onClick={() => {
                const { text, choice } = choiceFor(p, o)
                onAsk(text, { choice, fresh: turn?.fresh })
              }}
            >
              {o.label}
            </button>
          ))}
        </section>
      )
    case 'plan_proposed': {
      const id = p.planId as string
      return (
        <PlanCard
          payload={p}
          nodes={planNodes[id] ?? (p.nodes as TaskNode[])}
          confirmed={planConfirmed.has(id)}
        />
      )
    }
    case 'report':
      return <ReportCard report={p.report as Report} />
    case 'review':
      return <ReviewCard review={p.review as Review} />
    case 'settlement_proposed':
      return (
        <p className="note" role="status">
          已生成口径沉淀卡片，等待数据管理员确认。
        </p>
      )
    case 'error':
      return (
        <p className="error" role="alert">
          {(p.message as string) ?? '出错了'}
        </p>
      )
    default:
      return null
  }
}
