import { Alert } from '@heroui/react'
import { ClipboardCheck, MessageSquareWarning } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import { reasonLabel, shortTime, type AnswerFeedback } from '../lib/conversation'
import { formatTime } from '../lib/datasource'
import { percent, type CaliberReview } from '../lib/metrics'
import type { Signals } from '../lib/settlement'
import type { VerifiedQuestion } from '../lib/verified'
import { SettlementCards } from './SettlementCards'
import { PageHeader, PageShell, StatusChip } from './ui'
import { UsageRules } from './UsageRules'
import { CorrectionDialog, VerifiedQuestionList } from './VerifiedQuestions'

/** Recent down-rated answers, to see what the question answering gets wrong and correct it. */
function FeedbackList({
  onAsk,
  onPublished,
}: {
  onAsk?: (question: string) => void
  onPublished: () => void
}) {
  const [correcting, setCorrecting] = useState<AnswerFeedback | null>(null)
  const [published, setPublished] = useState<VerifiedQuestion[]>([])
  const [rows, setRows] = useState<AnswerFeedback[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.questions.feedback('down', 30).then(setRows, (e: Error) => setError(e.message))
  }, [])
  return (
    <section aria-labelledby="qa-feedback" className="mt-8 flex flex-col gap-3">
      <h3
        id="qa-feedback"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <MessageSquareWarning className="h-4 w-4 text-warning-soft-foreground" aria-hidden="true" />
        <span>问数反馈（近 30 天差评）</span>
      </h3>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {published.length > 0 && (
        <p role="status" className="m-0 text-xs font-medium text-success-soft-foreground">
          已发布：{published.map((v) => `「${v.question}」`).join('、')}
        </p>
      )}
      {rows && rows.length === 0 && (
        <p className="m-0 rounded-xl border border-separator bg-surface px-4 py-3 text-xs text-muted">
          近 30 天没有差评。
        </p>
      )}
      {rows && rows.length > 0 && (
        <div className="bi-table-wrap">
          <table className="feedback-table bi-table">
            <thead>
              <tr>
                <th scope="col">时间</th>
                <th scope="col">提问人</th>
                <th scope="col">问题</th>
                <th scope="col">理解为</th>
                <th scope="col">原因</th>
                <th scope="col">说明</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((f) => (
                <tr key={`${f.sessionId}-${f.seq}`}>
                  <td className="bi-num text-xs text-muted">{shortTime(f.updatedAt)}</td>
                  <td className="text-xs">{f.owner}</td>
                  <td className="text-xs font-medium text-foreground">
                    {f.question}
                    {f.question !== f.standalone && (
                      <span className="source text-muted">（即「{f.standalone}」）</span>
                    )}
                  </td>
                  <td className="text-xs text-muted">{f.understood}</td>
                  <td>
                    <StatusChip color="warning">{reasonLabel(f.reason)}</StatusChip>
                  </td>
                  <td className="text-xs text-muted">{f.comment ?? '—'}</td>
                  <td>
                    <span className="flex gap-3 whitespace-nowrap">
                      {onAsk && (
                        <button
                          type="button"
                          className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
                          aria-label={`复现「${f.standalone}」`}
                          onClick={() => onAsk(f.standalone)}
                        >
                          复现
                        </button>
                      )}
                      <button
                        type="button"
                        className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
                        aria-label={`修正「${f.question}」`}
                        onClick={() => setCorrecting(f)}
                      >
                        修正
                      </button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {correcting && (
        <CorrectionDialog
          key={`${correcting.sessionId}-${correcting.seq}`}
          feedback={correcting}
          onClose={() => setCorrecting(null)}
          onPublished={(added) => {
            setCorrecting(null)
            setPublished(added)
            onPublished()
          }}
        />
      )}
    </section>
  )
}

/** Says when cards and complaints pile up, and which complaint keeps coming back. */
function Reminder() {
  const [signals, setSignals] = useState<Signals | null>(null)
  useEffect(() => {
    // 提醒取不到时不影响页面其他部分。
    api.signals().then(setSignals, () => setSignals(null))
  }, [])
  if (!signals || (!signals.remind && signals.repeated.length === 0)) return null
  return (
    <div className="warning mb-6 flex flex-col gap-1" role="note" aria-label="待处理提醒">
      {signals.remind && (
        <p className="bi-num m-0">
          有 {signals.waiting} 项沉淀卡片和差评待处理
          {signals.oldest && `，最早的一项来自 ${formatTime(signals.oldest)}`}。
        </p>
      )}
      {signals.repeated.map((r) => (
        <p key={r.text} className="bi-num m-0">
          {r.people} 人在 {r.times} 条差评中提到「{r.text}」，可以考虑新增使用说明。
        </p>
      ))}
    </div>
  )
}

/** Metric caliber changes waiting for a second steward. */
function MetricReviews({ onOpenMetric }: { onOpenMetric?: (key: string) => void }) {
  const [rows, setRows] = useState<CaliberReview[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.metrics.reviews().then(setRows, (e: Error) => setError(e.message))
  }, [])
  return (
    <section aria-labelledby="metric-reviews" className="mb-8 flex flex-col gap-3">
      <h3
        id="metric-reviews"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <ClipboardCheck className="h-4 w-4 text-accent" aria-hidden="true" />
        <span>待评审的指标变更</span>
      </h3>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {rows && rows.length === 0 && (
        <p className="m-0 rounded-xl border border-separator bg-surface px-4 py-3 text-xs text-muted">
          没有待评审的指标口径变更。
        </p>
      )}
      {rows && rows.length > 0 && (
        <div className="bi-table-wrap">
          <table className="grid" aria-label="待评审的指标变更">
            <thead>
              <tr>
                <th scope="col">指标</th>
                <th scope="col">版本</th>
                <th scope="col">提交</th>
                <th scope="col">原因</th>
                <th scope="col">主要差异</th>
                <th scope="col">试算最大变化</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.caliberId}>
                  <td>
                    <div className="flex items-center gap-2">
                      <button
                        type="button"
                        className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground hover:text-accent"
                        aria-label={`评审「${r.metricName}」v${r.version}`}
                        onClick={() => onOpenMetric?.(r.metric)}
                      >
                        {r.metricName}
                      </button>
                      {r.newMetric && (
                        <StatusChip color="warning" className="warn-badge">
                          新指标
                        </StatusChip>
                      )}
                    </div>
                  </td>
                  <td className="mono text-xs">v{r.version}</td>
                  <td className="text-xs">
                    {r.proposedBy}
                    <div className="muted small bi-num text-[11px] text-muted">
                      {formatTime(r.submittedAt)}
                    </div>
                  </td>
                  <td className="text-xs text-foreground">{r.reason}</td>
                  <td className="text-xs text-muted">{r.diff.slice(0, 2).join('；')}</td>
                  <td className="num bi-num text-xs font-semibold">{percent(r.maxChange)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

/**
 * The data steward's queue: metric caliber changes to review, caliber and alias proposals from
 * conversations, the answers users rated down, the verified questions made from them and what to tell
 * the readers of the figures.
 */
export function StewardView({
  onAsk,
  onOpenMetric,
}: { onAsk?: (question: string) => void; onOpenMetric?: (key: string) => void } = {}) {
  const [publishes, setPublishes] = useState(0)
  const [error, setError] = useState<string | null>(null)

  return (
    <PageShell className="steward">
      <PageHeader
        title="口径治理"
        subtitle="集中评审指标口径变更、处理对话沉淀的口径/同义词提案，追踪用户反馈的问数偏差，并维护使用说明。"
      />
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {!error && <Reminder />}
      {!error && <MetricReviews onOpenMetric={onOpenMetric} />}

      <SettlementCards onOpenMetric={onOpenMetric} onError={setError} />

      {!error && (
        <>
          <FeedbackList onAsk={onAsk} onPublished={() => setPublishes((n) => n + 1)} />
          <VerifiedQuestionList key={publishes} />
          <UsageRules />
        </>
      )}
    </PageShell>
  )
}
