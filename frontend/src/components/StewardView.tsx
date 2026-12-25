import { Alert, Button, Card } from '@heroui/react'
import { Check, ClipboardCheck, MessageSquareWarning, RotateCcw, Sparkles, X } from 'lucide-react'
import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import { HintGovernance } from './HintGovernance'
import { DatasetChoiceSettings } from './DatasetChoiceSettings'
import { HolidaySettings } from './HolidaySettings'
import { reasonLabel, shortTime, type AnswerFeedback } from '../lib/conversation'
import { formatTime } from '../lib/datasource'
import { percent, type CaliberReview } from '../lib/metrics'
import type { SettlementCard } from '../lib/types'
import type { VerifiedQuestion } from '../lib/verified'
import { EmptyState, PageHeader, PageShell, StatusChip } from './ui'
import { CorrectionDialog, VerifiedQuestionList } from './VerifiedQuestions'

const STATUS: Record<string, string> = {
  PENDING: '待确认',
  VERIFYING: '评审中',
  REVISED: '内容已修改，评审中',
  DRAFT: '已退回修改',
  ACTIVE: '已生效',
  REJECTED: '已驳回',
  ROLLED_BACK: '已回滚',
}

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
 * conversations, the answers users rated down and the verified questions made from them.
 */
export function StewardView({
  user,
  onAsk,
  onOpenMetric,
  onOpenDataset,
}: {
  /** The signed-in user, who may not approve a caliber change they submitted. */
  user?: string
  onAsk?: (question: string) => void
  onOpenMetric?: (key: string) => void
  onOpenDataset?: (key: string) => void
} = {}) {
  const [cards, setCards] = useState<SettlementCard[] | null>(null)
  const [publishes, setPublishes] = useState(0)
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(() => {
    api.cards().then(setCards, (e: Error) => setError(e.message))
  }, [])
  useEffect(load, [load])

  const act = async (id: string, action: 'confirm' | 'activate' | 'reject' | 'rollback') => {
    setError(null)
    try {
      await api.cardAction(id, action)
      load()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  return (
    <PageShell className="steward">
      <PageHeader
        title="口径治理"
        subtitle="集中评审指标口径变更、处理对话沉淀的口径/同义词提案，并追踪用户反馈的问数偏差。"
      />
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {cards === null && !error && <p role="status">正在读取治理权限…</p>}
      {cards !== null && (
        <>
          <HintGovernance onOpenMetric={onOpenMetric} onOpenDataset={onOpenDataset} />
          {!error && <MetricReviews onOpenMetric={onOpenMetric} />}

          <section className="flex flex-col gap-3">
            <h3 className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground">
              <Sparkles className="h-4 w-4 text-accent" aria-hidden="true" />
              <span>对话沉淀卡片</span>
            </h3>
            {cards.length === 0 && <EmptyState title="暂无待处理的沉淀卡片。" />}
            <ul className="cards m-0 grid list-none gap-3 p-0 md:grid-cols-2">
              {cards.map((c) => {
                const color =
                  c.status === 'ACTIVE'
                    ? 'success'
                    : c.status === 'REJECTED' || c.status === 'ROLLED_BACK'
                      ? 'danger'
                      : 'warning'
                return (
                  <li key={c.id} className="card" aria-label={c.title}>
                    <Card className="flex h-full flex-col justify-between gap-3 rounded-2xl border border-border bg-surface p-5 shadow-xs">
                      <div className="flex flex-col gap-2">
                        <div className="flex items-start justify-between gap-2">
                          <h3 className="m-0 text-sm font-semibold text-foreground">{c.title}</h3>
                          <StatusChip color={color}>{STATUS[c.status] ?? c.status}</StatusChip>
                        </div>
                        <p className="m-0 text-xs text-muted">
                          状态：
                          <strong className="text-foreground">
                            {STATUS[c.status] ?? c.status}
                          </strong>{' '}
                          · 提出人 {c.proposedBy}
                        </p>
                        <p className="evidence m-0 rounded-xl bg-surface-secondary/60 px-3 py-2 text-xs leading-relaxed text-foreground">
                          来源：{c.evidence || '原会话已删除'}
                        </p>
                        {c.replay && (
                          <p className="bi-num m-0 text-xs text-muted">
                            回放：最大变化 {(c.replay.maxAbsChange * 100).toFixed(2)}%
                            {(c.replay.incomplete?.length ?? 0) > 0 &&
                              `，另有 ${String(c.replay.incomplete?.length)} 条已验证问句结果过多，没有比较`}
                          </p>
                        )}
                        {c.status === 'VERIFYING' && (
                          <p className="m-0 text-xs text-muted">
                            {c.confirmedBy === user
                              ? '你已提交评审，需由另一位数据管理员批准后生效。'
                              : `由 ${c.confirmedBy} 提交评审，批准后生效。`}
                          </p>
                        )}
                        {c.status === 'REVISED' && (
                          <p className="m-0 text-xs text-muted">
                            待评审的口径与这张卡片的描述和回放结果不一致，请在上方「待评审的指标变更」中核对后处理。
                          </p>
                        )}
                        {c.status === 'DRAFT' && (
                          <p className="m-0 text-xs text-muted">
                            评审未通过或已撤回，提交人 {c.confirmedBy}{' '}
                            可在指标详情中修改后重新提交。
                          </p>
                        )}
                      </div>
                      <div className="flex flex-wrap items-center gap-2 pt-1">
                        {c.status === 'PENDING' && (
                          <>
                            <Button
                              type="button"
                              variant="primary"
                              size="sm"
                              className="gap-1"
                              onPress={() => void act(c.id, 'confirm')}
                            >
                              <Check className="h-3.5 w-3.5" aria-hidden="true" />
                              <span>确认</span>
                            </Button>
                            <Button
                              type="button"
                              variant="danger-soft"
                              size="sm"
                              className="gap-1"
                              onPress={() => void act(c.id, 'reject')}
                            >
                              <X className="h-3.5 w-3.5" aria-hidden="true" />
                              <span>驳回</span>
                            </Button>
                          </>
                        )}
                        {c.status === 'VERIFYING' && c.confirmedBy !== user && (
                          <Button
                            type="button"
                            variant="primary"
                            size="sm"
                            onPress={() => void act(c.id, 'activate')}
                          >
                            批准生效
                          </Button>
                        )}
                        {c.status === 'ACTIVE' && c.type === 'METRIC_CALIBER' && (
                          <Button
                            type="button"
                            variant="secondary"
                            size="sm"
                            className="gap-1"
                            onPress={() => void act(c.id, 'rollback')}
                          >
                            <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                            <span>回滚</span>
                          </Button>
                        )}
                      </div>
                    </Card>
                  </li>
                )
              })}
            </ul>
          </section>

          {!error && (
            <>
              <FeedbackList onAsk={onAsk} onPublished={() => setPublishes((n) => n + 1)} />
              <VerifiedQuestionList key={publishes} />
              <DatasetChoiceSettings />
              <HolidaySettings />
            </>
          )}
        </>
      )}
    </PageShell>
  )
}
