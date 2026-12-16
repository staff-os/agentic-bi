import { useState } from 'react'
import type { SemanticQuery } from '../lib/dashboard'
import { api } from '../lib/api'
import { credibilityLabel } from '../lib/format'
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

/** An answer: text, chart and table; it can be added to a dashboard as a widget. */
function AnswerCard({
  payload: p,
  canBuildDashboards,
  onOpenDashboard,
}: {
  payload: Record<string, unknown>
  canBuildDashboards: boolean
  onOpenDashboard?: (id: string) => void
}) {
  const [adding, setAdding] = useState(false)
  const [added, setAdded] = useState<{ id: string; title: string } | null>(null)
  const result = p.result as QueryResult | undefined
  const query = p.query as SemanticQuery | undefined
  const chart = p.chart as ChartSpec | undefined
  return (
    <section className="card answer" aria-label="回答">
      <p>{p.text as string}</p>
      {Array.isArray(p.understood) && p.understood.length > 0 && (
        <p className="understood">理解为：{(p.understood as string[]).join('；')}</p>
      )}
      {result && chart && <Chart spec={chart} result={result} />}
      {result && <ResultTable result={result} />}
      {result && query && canBuildDashboards && (
        <div className="answer-actions">
          <button type="button" onClick={() => setAdding(true)}>
            添加到看板
          </button>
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
  onChoose,
  canBuildDashboards = false,
  onOpenDashboard,
}: {
  event: SessionEvent
  planNodes: Record<string, TaskNode[]>
  planConfirmed: Set<string>
  onChoose: (text: string) => void
  canBuildDashboards?: boolean
  onOpenDashboard?: (id: string) => void
}) {
  const p = event.payload
  switch (event.type) {
    case 'user_message':
      return <div className="bubble user">{p.text as string}</div>
    case 'answer':
      return (
        <AnswerCard
          payload={p}
          canBuildDashboards={canBuildDashboards}
          onOpenDashboard={onOpenDashboard}
        />
      )
    case 'clarification':
      return (
        <section className="card clarify" aria-label="需要澄清">
          <p>{p.question as string}</p>
          {(p.options as string[]).map((o) => (
            <button type="button" key={o} onClick={() => onChoose(o)}>
              {o}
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
