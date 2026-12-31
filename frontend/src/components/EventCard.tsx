import { GoalReferenceCard } from './goals/GoalProgressPanel'
import { EvidencePanel } from './EvidencePanel'
import { QualityNote } from './QualityNote'
import { Button } from '@heroui/react'
import {
  BarChart2,
  Check,
  CheckCircle2,
  Circle,
  Copy,
  Database,
  LayoutDashboard,
  ListChecks,
  Loader2,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  Star,
  Table2,
  ThumbsDown,
  ThumbsUp,
  X,
  XCircle,
} from 'lucide-react'
import { useState } from 'react'
import { OperationButton } from './chat/Diagnostics'
import { ApiError, api } from '../lib/api'
import { MeaningCorrection } from './MeaningCorrection'
import { specialMeasure } from '../lib/dashboard'
import { canAlertOn } from '../lib/alertFromAnswer'
import { BusinessChoiceCard } from './chat/BusinessChoiceCard'
import type { BusinessControls } from '../lib/business'
import { effectiveQuery, resultTime } from '../lib/queryTime'
import {
  answerExtras,
  bubbleText,
  choiceFor,
  clarifyOptions,
  followUpText,
  REASONS,
  type AskOptions,
} from '../lib/conversation'
import { datasetChoice, usedDataset } from '../lib/datasetChoice'
import type { SemanticQuery } from '../lib/dashboard'
import { credibilityLabel } from '../lib/format'
import type { ChartSpec, QueryResult, Report, Review, SessionEvent, TaskNode } from '../lib/types'
import {
  answerText,
  canConfirmPlan,
  defaultView,
  sourceNames,
  type TurnStatus,
} from '../lib/workspace'
import { Chart } from './Chart'
import { ResultTable } from './ResultTable'
import { PlanActions, type PlanActionContext } from './chat/PlanActions'
import { AnswerAlert } from './chat/AnswerAlert'
import { DownloadReport } from './chat/DownloadReport'
import { AddToDashboardDialog } from './dashboard/AddToDashboardDialog'

const STATUS: Record<string, string> = {
  TODO: '待执行',
  RUNNING: '执行中',
  DONE: '完成',
  FAILED: '失败',
  ABANDONED: '已放弃',
}

/** 自动归因与待确认的外部计划共用同一条进度时间线。 */
function PlanCard({
  payload,
  nodes,
  canConfirm,
  status,
  actions,
}: {
  status?: TurnStatus
  actions?: PlanActionContext
  payload: Record<string, unknown>
  nodes: TaskNode[]
  canConfirm: boolean
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const planId = payload.planId as string
  const [failedId, setFailedId] = useState<string>()
  const confirm = async () => {
    const finish = actions?.startDelivery?.()
    setFailedId(undefined)
    setBusy(true)
    setError(null)
    try {
      const result = await api.confirmPlan(planId, { addDimensions: [], removeNodes: [] })
      finish?.(result.operationId)
    } catch (e) {
      finish?.()
      if (e instanceof ApiError) setFailedId(e.operationId)
      setError((e as Error).message)
      setBusy(false)
    }
  }
  const doneCount = nodes.filter((n) => n.status === 'DONE').length
  return (
    <section
      className="card plan flex flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
      aria-label="分析计划"
    >
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="flex items-start gap-2.5">
          <span
            aria-hidden="true"
            className="mt-0.5 inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-md bg-surface-secondary text-foreground"
          >
            <ListChecks className="h-3.5 w-3.5" />
          </span>
          <div>
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="m-0 text-[13.5px] font-semibold text-foreground">分析计划</h3>
              {payload.skill !== 'anomaly-attribution' && (
                <span className="mono rounded bg-surface-secondary px-1.5 py-0.5 text-[11px] text-muted">
                  {payload.skill as string}
                </span>
              )}
            </div>
            <p className="mt-0.5 mb-0 text-xs leading-relaxed text-muted">
              {payload.description as string}
            </p>
          </div>
        </div>
        {nodes.length > 0 && (
          <span className="bi-num text-xs font-medium text-muted" role="status">
            {doneCount} / {nodes.length} 已完成
          </span>
        )}
      </div>

      {nodes.length > 0 && (
        <div
          className="h-1 overflow-hidden rounded-full bg-surface-secondary"
          role="progressbar"
          aria-label="分析进度"
          aria-valuenow={doneCount}
          aria-valuemin={0}
          aria-valuemax={nodes.length}
        >
          <div
            className="h-full rounded-full bg-foreground transition-[width] motion-reduce:transition-none"
            style={{ width: `${(100 * doneCount) / nodes.length}%` }}
          />
        </div>
      )}
      <ol className="relative m-0 ml-2.5 flex list-none flex-col gap-2.5 border-l border-separator py-0.5 pl-5">
        {nodes.map((n, idx) => {
          const isDone = n.status === 'DONE'
          const isRunning = n.status === 'RUNNING'
          const isFailed = n.status === 'FAILED'
          const statusTone = isFailed
            ? 'text-danger'
            : isRunning
              ? 'text-foreground font-semibold'
              : 'text-muted'
          return (
            <li key={n.id} data-status={n.status} className="relative flex flex-col gap-0.5">
              <span
                aria-hidden="true"
                className="absolute top-0.5 -left-[27px] flex h-4 w-4 items-center justify-center rounded-full bg-surface"
              >
                {isDone ? (
                  <CheckCircle2 className="h-3.5 w-3.5 text-muted" />
                ) : isRunning ? (
                  <Loader2 className="h-3.5 w-3.5 animate-spin text-foreground" />
                ) : isFailed ? (
                  <XCircle className="h-3.5 w-3.5 text-danger" />
                ) : (
                  <Circle className="h-3 w-3 text-muted/50" />
                )}
              </span>
              <div className="flex items-center justify-between gap-2 text-[13px]">
                <span className="font-medium text-foreground">
                  <span className="bi-num mr-1 text-xs text-muted">{idx + 1}.</span>
                  {n.title}
                </span>
                <span className={`status mono shrink-0 text-[11px] ${statusTone}`}>
                  {status === 'stopped' && n.status === 'ABANDONED'
                    ? '已停止'
                    : (STATUS[n.status] ?? n.status)}
                </span>
              </div>
              {n.summary && (
                <p className="summary m-0 text-xs leading-relaxed text-muted">{n.summary}</p>
              )}
            </li>
          )
        })}
      </ol>

      {payload.adjustable === true && actions && status && (
        <PlanActions key={status} id={planId} status={status} actions={actions} />
      )}
      {canConfirm && (
        <div className="flex justify-start pl-3">
          <Button type="button" variant="primary" size="sm" isDisabled={busy} onPress={confirm}>
            确认并执行
          </Button>
        </div>
      )}
      {error && (
        <p role="alert" className="error m-0">
          {error} <OperationButton id={failedId} />
        </p>
      )}
    </section>
  )
}

function ReportCard({ event }: { event: SessionEvent }) {
  const report = event.payload.report as Report
  return (
    <section
      className="card report flex flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
      aria-label="分析报告"
    >
      <h3 className="m-0 text-[15px] font-semibold tracking-tight text-foreground">
        {report.title}
      </h3>
      <p className="conclusion bi-callout-stripe bi-callout-teal m-0 text-base leading-relaxed font-semibold wrap-anywhere text-foreground">
        {report.conclusion}
      </p>
      <QualityNote
        value={event.payload.quality as import('../lib/quality').QueryQuality | undefined}
        compact
      />
      <ul className="m-0 flex list-none flex-col gap-2 p-0 text-sm text-foreground">
        {report.claims.map((c, i) => (
          <li
            key={i}
            data-kind={c.kind}
            className="flex items-start gap-2.5 rounded-lg border border-separator/80 bg-background px-3 py-2 text-[13px] leading-relaxed"
          >
            {c.kind === 'INFERENCE' && <span className="tag accent mt-0.5 shrink-0">推断</span>}
            <span>{c.text}</span>
          </li>
        ))}
      </ul>
      <EvidencePanel event={event} />
      <DownloadReport sessionId={event.sessionId} seq={event.seq} />
    </section>
  )
}

function ReviewCard({ review }: { review: Review }) {
  const pass = review.verdict === 'PASS'
  return (
    <section
      className={`card review bi-callout-stripe flex flex-col gap-1.5 text-xs ${
        pass ? 'bi-callout-teal' : 'bi-callout-danger'
      }`}
      aria-label="审查结论"
    >
      <p className="m-0 flex flex-wrap items-center gap-1.5 text-foreground">
        <ShieldCheck
          className={`h-4 w-4 shrink-0 ${pass ? 'text-success-soft-foreground' : 'text-danger'}`}
          aria-hidden="true"
        />
        <span>
          审查：<strong>{pass ? '通过' : '未通过'}</strong>，可信度{' '}
          <strong>{credibilityLabel(review.credibility)}</strong>，核对数字{' '}
          <span className="bi-num font-semibold">{review.checkedFigures}</span> 处
        </span>
      </p>
      {review.issues.length > 0 && (
        <ul className="m-0 list-disc pl-5 text-xs text-muted">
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
    <span className="feedback inline-flex flex-wrap items-center gap-1.5">
      <button
        type="button"
        aria-label="回答有用"
        aria-pressed={rating === 'up'}
        onClick={() => void rate('up')}
        className={`inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border transition-colors ${
          rating === 'up'
            ? 'border-accent/40 bg-accent-soft text-accent-soft-foreground'
            : 'border-border bg-surface text-muted hover:bg-surface-secondary hover:text-foreground'
        }`}
      >
        <ThumbsUp className="h-3.5 w-3.5" aria-hidden="true" />
      </button>
      <button
        type="button"
        aria-label="回答有问题"
        aria-pressed={rating === 'down' || asking}
        onClick={() => {
          setDone(false)
          setAsking(true)
        }}
        className={`inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border transition-colors ${
          rating === 'down' || asking
            ? 'border-danger/40 bg-danger-soft text-danger-soft-foreground'
            : 'border-border bg-surface text-muted hover:bg-surface-secondary hover:text-foreground'
        }`}
      >
        <ThumbsDown className="h-3.5 w-3.5" aria-hidden="true" />
      </button>
      {rating === 'down' && reason === 'metric' && !asking && (
        <MeaningCorrection sessionId={sessionId} seq={seq} />
      )}
      {done && (
        <span role="status" className="text-xs font-medium text-success-soft-foreground">
          已收到反馈
        </span>
      )}
      {error && (
        <span role="alert" className="text-xs text-danger">
          {error}
        </span>
      )}
      {asking && (
        <form
          className="feedback-form mt-2 flex w-full flex-col gap-3 rounded-xl border border-border bg-surface-secondary/70 p-3.5 text-xs"
          aria-label="反馈问题"
          onSubmit={(e) => {
            e.preventDefault()
            void rate('down', { reason, comment: comment.trim() || undefined })
          }}
        >
          <fieldset className="m-0 flex flex-wrap gap-3 border-0 p-0">
            <legend className="mb-1.5 text-xs font-semibold text-foreground">哪里不对？</legend>
            {REASONS.map((r) => (
              <label key={r.value} className="bi-choice">
                <input
                  type="radio"
                  name={`reason-${seq}`}
                  value={r.value}
                  checked={reason === r.value}
                  onChange={() => setReason(r.value)}
                />
                <span>{r.label}</span>
              </label>
            ))}
          </fieldset>
          <label className="flex flex-col gap-1 font-medium text-muted">
            补充说明（选填）
            <input
              className="bi-input w-full text-xs"
              value={comment}
              maxLength={500}
              onChange={(e) => setComment(e.target.value)}
            />
          </label>
          <div className="flex items-center gap-2">
            <Button type="submit" variant="primary" size="sm">
              提交
            </Button>
            <Button type="button" variant="ghost" size="sm" onPress={() => setAsking(false)}>
              取消
            </Button>
          </div>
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
  file,
  event,
  asked,
  onAsk,
  onSaved,
  savedQuestions,
  canBuildDashboards,
  onOpenDashboard,
  onOpenAnalysis,
  alertsAs,
  onOpenAlert,
  datasetNames,
}: {
  file?: boolean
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
  alertsAs?: string
  onOpenAlert?: (id: string) => void
}) {
  const p = event.payload
  const [adding, setAdding] = useState(false)
  const [added, setAdded] = useState<{ id: string; title: string } | null>(null)
  const [saved, setSaved] = useState(false)
  const [copied, setCopied] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const result = p.result as QueryResult | undefined
  const query = effectiveQuery(p)
  const time = result && resultTime(result, file)
  const restricted = query && specialMeasure(query)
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
  const used = usedDataset(p)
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
    <section className="answer flex flex-col gap-3" aria-label="回答">
      <p className="conclusion m-0 border-l-3 border-[var(--bi-teal)] pl-3 text-[17px] leading-relaxed font-semibold tracking-tight wrap-anywhere text-foreground">
        {p.text as string}
      </p>

      {result && result.lineage.datasets.length > 0 && (
        <p className="source-line m-0 flex items-center gap-1.5 text-xs text-muted">
          <Database className="h-3.5 w-3.5 shrink-0 text-accent" aria-hidden="true" />
          <span className="min-w-0 wrap-anywhere">
            数据来源：{sourceNames(result.lineage.datasets, datasetNames)}
            {time && <span className="bi-num"> · {time}</span>}
          </span>
        </p>
      )}

      {used && (
        <div className="flex flex-wrap items-center gap-2 text-xs text-muted">
          <span>问题没有指定数据，这次用的是「{used.name}」</span>
          {asked &&
            used.others.map((d) => (
              <button
                key={d.key}
                type="button"
                className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
                onClick={() => onAsk(asked, { choice: datasetChoice(asked, d) })}
              >
                换成「{d.name}」
              </button>
            ))}
        </div>
      )}

      {followUp && (
        <p className="follow-up m-0 flex flex-wrap items-center gap-2 rounded-lg bg-surface-secondary/80 px-3 py-1.5 text-xs text-muted">
          <span>{followUpText(followUp)}</span>
          {asked && (
            <button
              type="button"
              className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
              onClick={() => onAsk(asked, { fresh: true })}
            >
              不沿用上文
            </button>
          )}
        </p>
      )}

      {conditions.length > 0 ? (
        <div className="conditions flex flex-wrap items-center gap-1.5 text-xs">
          <span id={`understood-${event.seq}`} className="font-medium text-muted">
            理解为
          </span>
          <ul
            aria-labelledby={`understood-${event.seq}`}
            className="m-0 flex list-none flex-wrap items-center gap-1.5 p-0"
          >
            {conditions.map((c) => (
              <li
                key={c.kind + c.label}
                className={`chip ${c.kind} inline-flex items-center gap-1 rounded-full border border-border bg-surface-secondary px-2.5 py-0.5 text-xs font-medium text-foreground`}
              >
                <span>{c.label}</span>
                {c.remove && (
                  <button
                    type="button"
                    className="inline-flex h-4 w-4 cursor-pointer items-center justify-center rounded-full border-0 bg-transparent p-0 text-muted hover:bg-surface-tertiary hover:text-foreground"
                    aria-label={`去掉「${c.label}」`}
                    title={c.remove}
                    onClick={() => onAsk(c.remove ?? '')}
                  >
                    <X className="h-3 w-3" aria-hidden="true" />
                  </button>
                )}
              </li>
            ))}
          </ul>
          {source && (
            <span className="source rounded-full bg-surface-secondary/70 px-2 py-0.5 text-[11px] text-muted">
              {source}
            </span>
          )}
        </div>
      ) : (
        understood.length > 0 && (
          <p className="understood m-0 text-xs text-muted">理解为：{understood.join('；')}</p>
        )
      )}

      {result && hasChart && (
        <div
          className="view-switch inline-flex w-fit items-center gap-1 rounded-xl bg-surface-secondary p-1"
          role="group"
          aria-label="展示方式"
        >
          <button
            type="button"
            aria-pressed={view === 'chart'}
            onClick={() => setView('chart')}
            className={`inline-flex cursor-pointer items-center gap-1.5 rounded-lg border-0 px-3 py-1 text-xs transition-all ${
              view === 'chart'
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            <BarChart2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>图表</span>
          </button>
          <button
            type="button"
            aria-pressed={view === 'table'}
            onClick={() => setView('table')}
            className={`inline-flex cursor-pointer items-center gap-1.5 rounded-lg border-0 px-3 py-1 text-xs transition-all ${
              view === 'table'
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            <Table2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>表格</span>
          </button>
        </div>
      )}

      {result && chart && hasChart && view === 'chart' && (
        <div className="rounded-xl border border-separator/80 bg-surface-secondary/30 p-3">
          <Chart spec={chart} result={result} />
        </div>
      )}

      {result && (
        <ResultTable
          result={result}
          rowsHidden={hasChart && view === 'chart'}
          timeShown={result.lineage.datasets.length > 0}
        />
      )}

      {suggestions.length > 0 && (
        <div
          className="suggestions flex flex-wrap items-center gap-1.5 pt-1"
          role="group"
          aria-label="你还可以问"
        >
          <span className="inline-flex items-center gap-1 text-xs font-medium text-muted">
            <Sparkles className="h-3 w-3 text-accent" aria-hidden="true" />
            <span>你还可以问</span>
          </span>
          {suggestions.map((q) => (
            <button
              type="button"
              key={q}
              onClick={() => onAsk(q)}
              className="cursor-pointer rounded-full border border-border bg-surface-secondary/60 px-3 py-1 text-xs text-foreground transition-colors hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground"
            >
              {q}
            </button>
          ))}
        </div>
      )}

      {result && (
        <div className="answer-actions flex flex-wrap items-center gap-1.5 border-t border-separator/70 pt-3">
          {!file && (
            <>
              <EvidencePanel event={event} />
              <Feedback sessionId={event.sessionId} seq={event.seq} />
            </>
          )}

          <button
            type="button"
            onClick={() => void copy()}
            className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground"
          >
            {copied ? (
              <Check className="h-3.5 w-3.5 text-success-soft-foreground" aria-hidden="true" />
            ) : (
              <Copy className="h-3.5 w-3.5" aria-hidden="true" />
            )}
            <span>复制</span>
          </button>

          {query && canBuildDashboards && (
            <button
              type="button"
              onClick={() => setAdding(true)}
              className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground"
            >
              <LayoutDashboard className="h-3.5 w-3.5" aria-hidden="true" />
              <span>添加到看板</span>
            </button>
          )}

          {alertsAs && canAlertOn(query) && (
            <AnswerAlert
              source={event}
              me={alertsAs}
              query={query}
              conditions={conditions}
              onOpen={onOpenAlert}
            />
          )}

          {alertsAs && !restricted && query?.metrics.length === 1 && !query.time?.range && (
            <span className="order-last basis-full text-xs text-muted">
              请先明确统计周期，再将回答设为告警。
            </span>
          )}

          {restricted && (alertsAs || onOpenAnalysis) && (
            <span className="order-last basis-full text-xs text-muted">
              {restricted}暂不能直接用于
              {alertsAs && onOpenAnalysis ? '周期告警或分析台' : alertsAs ? '周期告警' : '分析台'}
              ，请先选择可完整表达该口径的已发布指标。
            </span>
          )}
          {query && onOpenAnalysis && !restricted && (
            <button
              type="button"
              onClick={() => onOpenAnalysis(query)}
              className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground"
            >
              <SlidersHorizontal className="h-3.5 w-3.5" aria-hidden="true" />
              <span>在分析中打开</span>
            </button>
          )}

          {!file && standalone && (
            <button
              type="button"
              aria-label={isSaved ? '★ 已收藏' : '☆ 收藏'}
              aria-pressed={isSaved}
              title={isSaved ? `已在常用问题中：${standalone}` : `将保存为：${standalone}`}
              onClick={() => void save()}
              disabled={isSaved}
              className={`inline-flex cursor-pointer items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors disabled:cursor-default ${
                isSaved
                  ? 'border-warning/30 bg-warning-soft text-warning-soft-foreground'
                  : 'border-border bg-surface text-muted hover:bg-surface-secondary hover:text-foreground'
              }`}
            >
              <Star className={`h-3.5 w-3.5 ${isSaved ? 'fill-current' : ''}`} aria-hidden="true" />
              <span>{isSaved ? '已收藏' : '收藏'}</span>
            </button>
          )}

          {copied && (
            <span role="status" className="text-xs text-success-soft-foreground">
              已复制结论和表格
            </span>
          )}
          {saved && standalone && (
            <span role="status" className="text-xs text-success-soft-foreground">
              已加入常用问题：{standalone}
            </span>
          )}
          {error && (
            <span role="alert" className="text-xs text-danger">
              {error}
            </span>
          )}
          {added && (
            <span
              role="status"
              className="inline-flex items-center gap-1.5 text-xs text-success-soft-foreground"
            >
              <span>已加入「{added.title}」的草稿，发布后其他人可见。</span>
              {onOpenDashboard && (
                <button
                  type="button"
                  className="link cursor-pointer border-0 bg-transparent p-0 font-semibold text-accent hover:underline"
                  onClick={() => onOpenDashboard(added.id)}
                >
                  打开看板
                </button>
              )}
            </span>
          )}
        </div>
      )}

      {adding && query && (
        <AddToDashboardDialog
          source={event}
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
  business,
  event,
  planNodes,
  planConfirmed,
  planActions,
  turn,
  onAsk,
  onRevise,
  onSaved,
  savedQuestions,
  canBuildDashboards = false,
  onOpenDashboard,
  onOpenAnalysis,
  alertsAs,
  onOpenAlert,
  datasetNames = new Map(),
}: {
  event: SessionEvent
  business?: BusinessControls
  /** Dataset names by key, for an answer's data source line. */
  datasetNames?: ReadonlyMap<string, string>
  planNodes: Record<string, TaskNode[]>
  planConfirmed: Set<string>
  planActions?: PlanActionContext
  /** The message this answer or clarification answers. */
  turn?: { asked: string; fresh: boolean; status: TurnStatus; file?: boolean }
  onAsk: (text: string, opts?: AskOptions) => void
  onRevise?: (text: string) => void
  onSaved?: () => void
  savedQuestions?: ReadonlySet<string>
  canBuildDashboards?: boolean
  onOpenDashboard?: (id: string) => void
  onOpenAnalysis?: (query: SemanticQuery) => void
  /** Who new alerts are for; missing when the user may not create any. */
  alertsAs?: string
  onOpenAlert?: (id: string) => void
}) {
  const p = event.payload
  switch (event.type) {
    case 'user_message':
      return (
        <div className="bubble user max-w-[82%] self-end rounded-2xl rounded-tr-sm bg-accent px-4 py-2.5 text-sm text-accent-foreground">
          {bubbleText(p)}
        </div>
      )
    case 'goal_progress':
      return (
        <GoalReferenceCard
          reference={String(p.goalRef)}
          open={onOpenDashboard}
          canPin={canBuildDashboards}
        />
      )
    case 'answer':
      return (
        <AnswerCard
          file={turn?.file}
          event={event}
          asked={turn?.asked ?? ''}
          onAsk={onAsk}
          onSaved={onSaved}
          savedQuestions={savedQuestions}
          canBuildDashboards={!turn?.file && canBuildDashboards}
          onOpenDashboard={onOpenDashboard}
          onOpenAnalysis={turn?.file ? undefined : onOpenAnalysis}
          alertsAs={turn?.file ? undefined : alertsAs}
          onOpenAlert={onOpenAlert}
          datasetNames={datasetNames}
        />
      )
    case 'out_of_scope':
      return (
        <section
          className="card out-of-scope flex flex-col items-start gap-2.5 rounded-xl border border-warning/35 bg-warning-soft/50 p-4 text-sm"
          aria-label="不在所选数据中"
        >
          <p className="m-0 text-foreground">{p.text as string}</p>
          {!turn?.file && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              onPress={() => onAsk(p.question as string, { datasets: [], fresh: turn?.fresh })}
            >
              取消限定后重问
            </Button>
          )}
        </section>
      )
    case 'business_clarification':
    case 'business_preview':
      return <BusinessChoiceCard event={event} controls={business} onRevise={onRevise} />
    case 'clarification':
      if (!clarifyOptions(p).length) {
        return (
          <>
            <section className="card clarify text-sm" aria-label="需要澄清">
              <p>
                {typeof p.question === 'string' && p.question.trim()
                  ? p.question
                  : '没有可供选择的选项。请重新描述问题，或用「@ 选择数据」切换数据集。若没有可用指标，请联系数据管理员。'}
              </p>
            </section>
            {!turn?.file && <MeaningCorrection sessionId={event.sessionId} seq={event.seq} />}
          </>
        )
      }
      return (
        <>
          <section
            className="card clarify flex flex-col gap-2.5 rounded-xl border border-accent/25 bg-accent-soft/40 p-4 text-sm"
            aria-label="需要澄清"
          >
            <p className="m-0 font-medium text-foreground">{p.question as string}</p>
            <div className="flex flex-wrap gap-2">
              {clarifyOptions(p).map((o) => (
                <Button
                  key={o.value}
                  type="button"
                  variant="secondary"
                  size="sm"
                  className="h-auto min-h-8 max-w-full py-1 text-left whitespace-normal"
                  isDisabled={p.kind === 'revise' && !onRevise}
                  onPress={() => {
                    if (p.kind === 'revise') {
                      if (typeof p.original === 'string' && p.original.trim())
                        onRevise?.(p.original)
                      return
                    }
                    const { text, choice } = choiceFor(p, o)
                    onAsk(text, { choice, fresh: turn?.fresh })
                  }}
                >
                  {o.label}
                </Button>
              ))}
            </div>
          </section>
          {!turn?.file && <MeaningCorrection sessionId={event.sessionId} seq={event.seq} />}
        </>
      )
    case 'plan_proposed': {
      const id = p.planId as string
      const nodes = planNodes[id] ?? (p.nodes as TaskNode[])
      return (
        <PlanCard
          payload={p}
          nodes={nodes}
          status={turn?.status}
          actions={planActions}
          canConfirm={canConfirmPlan(
            p.requiresConfirmation,
            turn?.status,
            planConfirmed.has(id),
            nodes,
          )}
        />
      )
    }
    case 'report':
      return <ReportCard event={event} />
    case 'review':
      return <ReviewCard review={p.review as Review} />
    case 'settlement_proposed':
      return (
        <p className="note notice m-0" role="status">
          已生成口径沉淀卡片，等待数据管理员确认。
        </p>
      )
    case 'error':
      return (
        <p className="error m-0" role="alert">
          {(p.message as string) ?? '出错了'}
        </p>
      )
    default:
      return null
  }
}
