import { QualityNote } from '../QualityNote'
import {
  AlertTriangle,
  FileText,
  PanelRightClose,
  ShieldCheck,
  SlidersHorizontal,
} from 'lucide-react'
import { useMemo, useState, type Ref } from 'react'
import { bubbleText } from '../../lib/conversation'
import { askedChanges, askedColumns, type SemanticQuery } from '../../lib/dashboard'
import { credibilityLabel, formatCell } from '../../lib/format'
import { effectiveQuery, resultTime } from '../../lib/queryTime'
import type { DataFreshness } from '../../lib/freshness'
import { caliberSummary, mergeStepLineages } from '../../lib/lineage'
import type {
  ChartSpec,
  QueryLineage,
  QueryResult,
  Report,
  Review,
  SessionEvent,
  StepLineage,
  TaskNode,
} from '../../lib/types'
import { defaultView, sourceNames, type Turn } from '../../lib/workspace'
import { CaliberLineageView } from '../CaliberLineageView'
import { Chart } from '../Chart'
import { ResultTable } from '../ResultTable'
import { DownloadReport } from './DownloadReport'

type ArtifactTab = 'report' | 'table' | 'lineage'

export interface ArtifactSnapshot {
  turnIndex: number
  question: string
  at: string
  report: Report | null
  reportEvent: SessionEvent | null
  review: Review | null
  stopped: boolean
  planSkill: string | null
  planDescription: string | null
  nodes: TaskNode[]
  answerEvent: SessionEvent | null
  answerText: string | null
  result: QueryResult | null
  chart: ChartSpec | null
  query: SemanticQuery | null
  stepLineages: StepLineage[]
}

function extractStepLineages(
  reportEv: SessionEvent | undefined,
  replies: SessionEvent[],
  nodes: TaskNode[],
): StepLineage[] {
  const raw = reportEv?.payload.stepLineages
  if (Array.isArray(raw) && raw.length > 0) {
    return raw.filter(
      (x): x is StepLineage =>
        typeof x === 'object' && x !== null && 'lineage' in x && typeof x.nodeId === 'string',
    )
  }
  const byId = new Map<string, TaskNode>()
  for (const n of nodes) byId.set(n.id, n)
  const out = new Map<string, StepLineage>()
  for (const ev of replies) {
    if (ev.type !== 'node_done') continue
    const nodeId = typeof ev.payload.node === 'string' ? ev.payload.node : null
    const lin = ev.payload.lineage as QueryLineage | undefined
    if (!nodeId || !lin) continue
    const node = byId.get(nodeId)
    out.set(nodeId, {
      nodeId,
      title: typeof ev.payload.title === 'string' ? ev.payload.title : (node?.title ?? nodeId),
      tool: typeof ev.payload.tool === 'string' ? ev.payload.tool : (node?.tool ?? ''),
      lineage: lin,
      sql: typeof ev.payload.sql === 'string' ? ev.payload.sql : undefined,
      freshness: Array.isArray(ev.payload.freshness)
        ? (ev.payload.freshness as DataFreshness[])
        : undefined,
    })
  }
  return [...out.values()]
}

/** Extracts the structured research brief payload from a conversation turn. */
export function extractArtifact(
  turn: Turn,
  turnIndex: number,
  allPlanNodes: Record<string, TaskNode[]>,
): ArtifactSnapshot | null {
  const reportEv = turn.replies.findLast((e) => e.type === 'report')
  const reviewEv = turn.replies.findLast((e) => e.type === 'review')
  const planEv = turn.replies.findLast((e) => e.type === 'plan_proposed')
  const answerEv = turn.replies.findLast((e) => e.type === 'answer')

  const report = (reportEv?.payload.report as Report | undefined) ?? null
  const review = (reviewEv?.payload.review as Review | undefined) ?? null
  const planId = typeof planEv?.payload.planId === 'string' ? planEv.payload.planId : null
  const nodes = planId
    ? (allPlanNodes[planId] ?? (planEv?.payload.nodes as TaskNode[] | undefined) ?? [])
    : []
  const result = (answerEv?.payload.result as QueryResult | undefined) ?? null
  const chart = (answerEv?.payload.chart as ChartSpec | undefined) ?? null
  const query = effectiveQuery(answerEv?.payload) ?? null
  const answerText = typeof answerEv?.payload.text === 'string' ? answerEv.payload.text : null
  const stepLineages = extractStepLineages(reportEv, turn.replies, nodes)

  if (!report && !review && !result && nodes.length === 0) return null

  return {
    turnIndex,
    question: turn.user ? bubbleText(turn.user.payload) : (report?.title ?? '分析研报'),
    at: turn.at,
    report,
    reportEvent: reportEv ?? null,
    review,
    stopped: turn.status === 'stopped',
    planSkill: typeof planEv?.payload.skill === 'string' ? planEv.payload.skill : null,
    planDescription:
      typeof planEv?.payload.description === 'string' ? planEv.payload.description : null,
    nodes,
    answerEvent: answerEv ?? null,
    answerText,
    result,
    chart,
    query,
    stepLineages,
  }
}

const NODE_STATUS_LABEL: Record<string, string> = {
  TODO: '待执行',
  RUNNING: '执行中',
  DONE: '完成',
  FAILED: '失败',
  ABANDONED: '已放弃',
}

/** Extracts quick KPI tiles from a QueryResult or Report conclusion without fabricating figures. */
function buildKpis(
  snapshot: ArtifactSnapshot,
): { label: string; value: string; sub?: string; tone?: 'neg' | 'pos' | 'neutral' }[] {
  const { result, report, review, nodes } = snapshot
  const items: { label: string; value: string; sub?: string; tone?: 'neg' | 'pos' | 'neutral' }[] =
    []

  if (result && result.rows.length > 0) {
    const metricCols = [...askedColumns(result.columns), ...askedChanges(result.columns)]
    const primaryRow = result.total ?? result.rows[0]
    if (primaryRow) {
      for (const col of metricCols.slice(0, 3)) {
        const raw = primaryRow[col.name]
        if (raw === undefined || raw === null) continue
        const formatted = formatCell(raw, col)
        const num = typeof raw === 'number' ? raw : Number(raw)
        const isCompare =
          col.role === 'compare' || (col.role !== 'derived' && col.format === 'percent')
        const tone =
          isCompare && Number.isFinite(num)
            ? num < 0
              ? 'neg'
              : num > 0
                ? 'pos'
                : 'neutral'
            : 'neutral'
        items.push({
          label: col.label || col.name,
          value: formatted,
          sub: result.total
            ? '汇总值'
            : result.truncated
              ? `首行 · 已返回 ${result.rowCount} 行`
              : `首行 · 共 ${result.rowCount} 行`,
          tone,
        })
      }
    }
    if (items.length > 0) return items
  }

  if (report) {
    const pctMatch = report.conclusion.match(/([+-]?\d+(?:\.\d+)?%)/)
    const amtMatch = report.conclusion.match(/(\d+(?:\.\d+)?\s*[万亿元笔单]+)/)
    const amt = amtMatch?.[1]
    if (amt) {
      items.push({
        label: '核心观测指标',
        value: amt.replace(/\s+/g, ''),
        sub: '研报口径核验值',
        tone: 'neutral',
      })
    }
    const pct = pctMatch?.[1]
    if (pct) {
      items.push({
        label: '关键变动幅度',
        value: pct,
        sub: pct.startsWith('-') ? '负向异动' : '周期变动',
        tone: pct.startsWith('-') ? 'neg' : pct.startsWith('+') ? 'pos' : 'neutral',
      })
    }
    if (review) {
      items.push({
        label: '隔离审查核验',
        value: review.verdict === 'PASS' ? `${review.checkedFigures} 处通过` : '待复核',
        sub: `可信度：${credibilityLabel(review.credibility)}`,
        tone: review.verdict === 'PASS' ? 'pos' : 'neg',
      })
    } else if (nodes.length > 0) {
      const done = nodes.filter((n) => n.status === 'DONE').length
      items.push({
        label: '归因步骤进度',
        value: `${done} / ${nodes.length}`,
        sub: snapshot.planSkill ?? 'DAG 执行流',
        tone: 'neutral',
      })
    }
  }

  return items.slice(0, 3)
}

/**
 * Right-hand Monochrome Graphite Research Artifact Pane (V1 two-column architecture).
 * Synchronizes with the active conversation turn and exposes 3 tabs:
 * 归因研报 (Executive Brief) · 明细数据 (Data / Step Matrix) · 口径溯源 (Caliber & Review Lineage).
 */
export function ResearchArtifactPane({
  snapshot,
  datasetNames,
  onOpenAnalysis,
  compact = false,
  closeRef,
  onClose,
}: {
  snapshot: ArtifactSnapshot
  datasetNames: ReadonlyMap<string, string>
  onOpenAnalysis?: (query: SemanticQuery) => void
  /** The pane takes the place of the conversation, so closing it goes back there. */
  compact?: boolean
  closeRef?: Ref<HTMLButtonElement>
  onClose: () => void
}) {
  const [tab, setTab] = useState<ArtifactTab>('report')

  const kpis = useMemo(() => buildKpis(snapshot), [snapshot])
  const hasChart = snapshot.chart ? defaultView(snapshot.chart) !== null : false
  const mergedLineage = useMemo(
    () => snapshot.result?.lineage ?? mergeStepLineages(snapshot.stepLineages),
    [snapshot.result, snapshot.stepLineages],
  )
  const datasets = mergedLineage?.datasets ?? []
  const { file, text: caliber } = caliberSummary(mergedLineage)
  const datasetSummary = datasets.length > 0 ? sourceNames(datasets, datasetNames) : null

  const { incidentClaims, regularClaims } = useMemo(() => {
    const claims = snapshot.report?.claims ?? []
    const incident: typeof claims = []
    const regular: typeof claims = []
    for (const c of claims) {
      if (/(?:INC-\d+|故障|事故|停播|运维事件|业务事件)/.test(c.text)) {
        incident.push(c)
      } else {
        regular.push(c)
      }
    }
    return { incidentClaims: incident, regularClaims: regular }
  }, [snapshot.report])

  const reviewPass = snapshot.review?.verdict === 'PASS'

  return (
    <aside className="bi-artifact-pane" aria-label="研报预览">
      <header className="flex h-[52px] shrink-0 items-center justify-between gap-2 border-b border-separator px-5">
        <div
          className="inline-flex items-center gap-0.5 rounded-lg bg-surface-secondary p-0.5"
          role="tablist"
          aria-label="研报视图切换"
        >
          {(
            [
              ['report', snapshot.report ? '归因研报' : '分析概览'],
              ['table', '明细数据'],
              ['lineage', '口径溯源'],
            ] as const
          ).map(([key, label]) => (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={tab === key}
              onClick={() => setTab(key)}
              className={`cursor-pointer rounded-md border-0 px-2.5 py-1 text-xs transition-[color,box-shadow] duration-150 ${
                tab === key
                  ? 'bg-surface font-semibold text-foreground shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              {label}
            </button>
          ))}
        </div>

        <div className="flex items-center gap-1">
          {snapshot.report && snapshot.reportEvent && (
            <DownloadReport
              iconOnly
              sessionId={snapshot.reportEvent.sessionId}
              seq={snapshot.reportEvent.seq}
            />
          )}
          <button
            ref={closeRef}
            type="button"
            aria-label={compact ? undefined : '收起研报视图'}
            title={compact ? undefined : '收起研报视图'}
            onClick={onClose}
            className={`inline-flex h-8 cursor-pointer items-center justify-center rounded-md border-0 bg-transparent text-muted transition-colors hover:bg-surface-secondary hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent ${
              compact ? 'px-2 text-xs font-medium' : 'w-8'
            }`}
          >
            {compact ? '返回对话' : <PanelRightClose className="h-4 w-4" aria-hidden="true" />}
          </button>
        </div>
      </header>

      <div className="flex-1 overflow-y-auto px-6 py-5">
        {tab === 'report' && (
          <div className="flex flex-col gap-5">
            <div>
              <div className="mb-1 flex flex-wrap items-center justify-between gap-2">
                <div className="bi-artifact-kicker">
                  {snapshot.report
                    ? `ANOMALY ATTRIBUTION BRIEF${snapshot.planSkill ? ` · ${snapshot.planSkill}` : ''}`
                    : 'SEMANTIC ANALYSIS BRIEF'}
                </div>
                {snapshot.review ? (
                  <button
                    type="button"
                    onClick={() => setTab('lineage')}
                    className={
                      reviewPass
                        ? 'bi-teal-pill cursor-pointer border-0'
                        : 'inline-flex cursor-pointer items-center gap-1.5 rounded-full border-0 bg-warning-soft px-2.5 py-0.5 text-[11.5px] font-medium text-warning-soft-foreground'
                    }
                  >
                    <span
                      className={reviewPass ? 'bi-dot-teal' : 'h-1.5 w-1.5 rounded-full bg-warning'}
                    />
                    <span>{reviewPass ? 'bi-review 已核验' : '审查待复核'}</span>
                  </button>
                ) : snapshot.result ? (
                  <button
                    type="button"
                    onClick={() => setTab('lineage')}
                    className="bi-teal-pill cursor-pointer border-0"
                  >
                    <span className="bi-dot-teal" />
                    <span>{file ? '文件统计' : '口径已确权'}</span>
                  </button>
                ) : null}
              </div>
              <h2 className="m-0 text-lg leading-snug font-bold tracking-tight text-foreground">
                {snapshot.report?.title ?? snapshot.question}
              </h2>
              {(datasetSummary || caliber) && (
                <p className="mt-1 mb-0 flex flex-wrap items-center gap-2 text-xs text-muted">
                  {datasetSummary && (
                    <span className="wrap-anywhere">数据源：{datasetSummary}</span>
                  )}
                  {snapshot.result && (
                    <span className="bi-num">{resultTime(snapshot.result, file)}</span>
                  )}
                  {caliber && <span className="wrap-anywhere">· 口径：{caliber}</span>}
                </p>
              )}
            </div>

            {kpis.length > 0 && (
              <div className="grid grid-cols-3 gap-2.5">
                {kpis.map((k) => (
                  <div
                    key={k.label}
                    className="rounded-xl border border-separator bg-background px-3.5 py-3"
                  >
                    <div className="text-[11px] font-medium text-muted">{k.label}</div>
                    <div
                      className={`bi-num mt-1 text-xl font-bold tracking-tight ${
                        k.tone === 'neg'
                          ? 'text-danger'
                          : k.tone === 'pos'
                            ? 'text-success-soft-foreground'
                            : 'text-foreground'
                      }`}
                    >
                      {k.value}
                    </div>
                    {k.sub && <div className="mt-1 text-[11px] text-muted">{k.sub}</div>}
                  </div>
                ))}
              </div>
            )}

            <QualityNote
              value={
                snapshot.result?.quality ??
                (snapshot.reportEvent?.payload.quality as
                  import('../../lib/quality').QueryQuality | undefined)
              }
            />
            {(snapshot.report?.conclusion || snapshot.answerText) && (
              <div className="bi-callout-stripe">
                <div className="mb-1 text-[11px] font-semibold tracking-wider text-muted uppercase">
                  核心结论
                </div>
                <p className="m-0 text-[13.5px] leading-relaxed font-medium text-foreground">
                  {snapshot.report?.conclusion ?? snapshot.answerText}
                </p>
              </div>
            )}

            {snapshot.result && snapshot.chart && hasChart && (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-foreground">可视化视图</span>
                  {snapshot.query && onOpenAnalysis && (
                    <button
                      type="button"
                      onClick={() => {
                        if (snapshot.query) onOpenAnalysis(snapshot.query)
                      }}
                      className="inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 text-xs font-medium text-muted hover:text-foreground"
                    >
                      <SlidersHorizontal className="h-3.5 w-3.5" aria-hidden="true" />
                      <span>在自助分析中打开</span>
                    </button>
                  )}
                </div>
                <div className="rounded-xl border border-separator bg-background p-3">
                  <Chart spec={snapshot.chart} result={snapshot.result} />
                </div>
              </div>
            )}

            {regularClaims.length > 0 && (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-foreground">证据拆解与关键发现</span>
                  <span className="text-[11px] text-muted">共 {regularClaims.length} 条</span>
                </div>
                <ul className="m-0 flex list-none flex-col gap-2 p-0">
                  {regularClaims.map((c, idx) => (
                    <li
                      key={idx}
                      className="flex items-start gap-2.5 rounded-lg border border-separator bg-background px-3.5 py-2.5 text-[13px] leading-relaxed text-foreground"
                    >
                      <span className="mono mt-0.5 shrink-0 rounded bg-surface-secondary px-1.5 py-0.5 text-[10px] font-semibold text-muted">
                        {c.kind === 'INFERENCE' ? '推断' : `0${idx + 1}`}
                      </span>
                      <span>{c.text}</span>
                    </li>
                  ))}
                </ul>
              </div>
            )}

            {incidentClaims.length > 0 && (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-foreground">同期关联业务事件</span>
                  <span className="text-[11px] text-muted">事件召回印证</span>
                </div>
                {incidentClaims.map((c, idx) => (
                  <div key={idx} className="bi-callout-stripe bi-callout-danger">
                    <div className="mb-1 flex items-center gap-1.5 text-xs font-semibold text-danger">
                      <AlertTriangle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                      <span>异常事件证据</span>
                    </div>
                    <p className="m-0 text-[13px] leading-relaxed text-foreground">{c.text}</p>
                  </div>
                ))}
              </div>
            )}

            {!snapshot.report && snapshot.nodes.length > 0 && (
              <div className="flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className="text-xs font-semibold text-foreground">
                    {snapshot.stopped ? '分析已停止' : '分析进度'}
                  </span>
                  <span className="bi-num text-[11px] text-muted">
                    {snapshot.nodes.filter((n) => n.status === 'DONE').length}/
                    {snapshot.nodes.length} 完成
                  </span>
                </div>
                <div className="flex flex-col gap-2">
                  {snapshot.nodes.map((n, i) => (
                    <div
                      key={n.id}
                      className="rounded-lg border border-separator bg-background px-3.5 py-2.5"
                    >
                      <div className="flex items-center justify-between gap-2 text-[13px]">
                        <span className="font-medium text-foreground">
                          <span className="mono mr-1.5 text-xs text-muted">{i + 1}.</span>
                          {n.title}
                        </span>
                        <span className="mono text-[11px] text-muted">
                          {snapshot.stopped && n.status === 'ABANDONED'
                            ? '已停止'
                            : (NODE_STATUS_LABEL[n.status] ?? n.status)}
                        </span>
                      </div>
                      {n.summary && (
                        <p className="mt-1 mb-0 text-xs leading-relaxed text-muted">{n.summary}</p>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        )}

        {tab === 'table' && (
          <div className="flex flex-col gap-4">
            <div>
              <div className="bi-artifact-kicker mb-1">UNDERLYING DATA & EXECUTION MATRIX</div>
              <h3 className="m-0 text-base font-bold text-foreground">明细数据与拆解结果</h3>
            </div>

            {snapshot.result ? (
              <ResultTable result={snapshot.result} />
            ) : snapshot.nodes.length > 0 ? (
              <table className="w-full border-collapse text-xs">
                <thead>
                  <tr className="border-b border-border text-left text-[11px] text-muted">
                    <th className="py-2 pr-2 font-semibold">#</th>
                    <th className="py-2 pr-3 font-semibold">拆解步骤</th>
                    <th className="py-2 pr-3 font-semibold">执行摘要</th>
                    <th className="py-2 text-right font-semibold">状态</th>
                  </tr>
                </thead>
                <tbody>
                  {snapshot.nodes.map((n, i) => (
                    <tr key={n.id} className="border-b border-separator align-top">
                      <td className="mono py-2.5 pr-2 text-muted">{i + 1}</td>
                      <td className="py-2.5 pr-3 font-medium text-foreground">{n.title}</td>
                      <td className="py-2.5 pr-3 leading-relaxed text-muted">{n.summary || '—'}</td>
                      <td className="mono py-2.5 text-right text-muted">
                        {snapshot.stopped && n.status === 'ABANDONED'
                          ? '已停止'
                          : (NODE_STATUS_LABEL[n.status] ?? n.status)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            ) : (
              <div className="flex flex-col items-center justify-center gap-2 rounded-xl border border-separator bg-background py-10 text-xs text-muted">
                <FileText className="h-5 w-5 opacity-50" aria-hidden="true" />
                <span>当前轮次暂无可展示的明细数据表</span>
              </div>
            )}
          </div>
        )}

        {tab === 'lineage' && (
          <div className="flex flex-col gap-5">
            <div>
              <div className="bi-artifact-kicker mb-1">CALIBER &amp; LINEAGE VERIFICATION</div>
              <h3 className="m-0 text-base font-bold text-foreground">隔离审查与口径溯源</h3>
            </div>

            {snapshot.review && (
              <div
                className={`bi-callout-stripe ${reviewPass ? 'bi-callout-teal' : 'bi-callout-danger'}`}
              >
                <div className="mb-2 flex items-center gap-2 text-xs font-semibold text-foreground">
                  <ShieldCheck
                    className="h-4 w-4 text-success-soft-foreground"
                    aria-hidden="true"
                  />
                  <span>bi-review 隔离审查 · {reviewPass ? '校验通过' : '发现待复核项'}</span>
                </div>
                <div className="flex flex-col gap-1.5 text-xs text-muted">
                  <div className="flex items-center justify-between">
                    <span>可信度评级</span>
                    <span className="mono font-semibold text-foreground">
                      {credibilityLabel(snapshot.review.credibility)}
                    </span>
                  </div>
                  <div className="flex items-center justify-between">
                    <span>逐数核对处数</span>
                    <span className="mono font-semibold text-foreground">
                      {snapshot.review.checkedFigures} 处
                    </span>
                  </div>
                  <div className="flex items-center justify-between">
                    <span>审查结论</span>
                    <span
                      className={`mono font-semibold ${reviewPass ? 'text-success-soft-foreground' : 'text-danger'}`}
                    >
                      {snapshot.review.verdict}
                    </span>
                  </div>
                </div>
                {snapshot.review.issues.length > 0 && (
                  <ul className="mt-2.5 mb-0 list-disc pl-4 text-xs text-muted">
                    {snapshot.review.issues.map((item, idx) => (
                      <li key={idx}>{item.problem}</li>
                    ))}
                  </ul>
                )}
              </div>
            )}

            <CaliberLineageView
              lineage={snapshot.result?.lineage ?? null}
              sql={snapshot.result?.sql ?? null}
              freshness={snapshot.result?.freshness}
              stepLineages={snapshot.stepLineages}
              datasetNames={datasetNames}
              cached={snapshot.result?.cached}
            />

            {!snapshot.result?.sql &&
              snapshot.stepLineages.length === 0 &&
              snapshot.nodes.length > 0 && (
                <div className="flex flex-col gap-2">
                  <div className="text-xs font-semibold text-foreground">DAG 算子执行链路</div>
                  <pre className="bi-code-block">
                    {snapshot.nodes
                      .map(
                        (n, i) =>
                          `[${i + 1}] ${n.tool || 'semantic-node'} -> ${n.title} (${n.status})`,
                      )
                      .join('\n')}
                  </pre>
                </div>
              )}
          </div>
        )}
      </div>
    </aside>
  )
}
