import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import { reasonLabel, shortTime, type AnswerFeedback } from '../lib/conversation'
import { formatTime } from '../lib/datasource'
import { percent, type CaliberReview } from '../lib/metrics'
import type { SettlementCard } from '../lib/types'

const STATUS: Record<string, string> = {
  PENDING: '待确认',
  VERIFYING: '回放验证中',
  ACTIVE: '已生效',
  REJECTED: '已驳回',
  ROLLED_BACK: '已回滚',
}

/** Recent down-rated answers, to see what the question answering gets wrong. */
function FeedbackList({ onAsk }: { onAsk?: (question: string) => void }) {
  const [rows, setRows] = useState<AnswerFeedback[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.questions.feedback('down', 30).then(setRows, (e: Error) => setError(e.message))
  }, [])
  return (
    <section aria-labelledby="qa-feedback">
      <h3 id="qa-feedback">问数反馈（近 30 天差评）</h3>
      {error && <p role="alert">{error}</p>}
      {rows && rows.length === 0 && <p>近 30 天没有差评。</p>}
      {rows && rows.length > 0 && (
        <table className="feedback-table">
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
                <td>{shortTime(f.updatedAt)}</td>
                <td>{f.owner}</td>
                <td>
                  {f.question}
                  {f.question !== f.standalone && (
                    <span className="source">（即「{f.standalone}」）</span>
                  )}
                </td>
                <td>{f.understood}</td>
                <td>{reasonLabel(f.reason)}</td>
                <td>{f.comment ?? '—'}</td>
                <td>
                  {onAsk && (
                    <button
                      type="button"
                      className="link"
                      aria-label={`复现「${f.standalone}」`}
                      onClick={() => onAsk(f.standalone)}
                    >
                      复现
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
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
    <section aria-labelledby="metric-reviews">
      <h3 id="metric-reviews">待评审的指标变更</h3>
      {error && <p role="alert">{error}</p>}
      {rows && rows.length === 0 && <p>没有待评审的指标口径变更。</p>}
      {rows && rows.length > 0 && (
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
                  <button
                    type="button"
                    className="link"
                    aria-label={`评审「${r.metricName}」v${r.version}`}
                    onClick={() => onOpenMetric?.(r.metric)}
                  >
                    {r.metricName}
                  </button>
                  {r.newMetric && <span className="badge warn-badge">新指标</span>}
                </td>
                <td className="mono">v{r.version}</td>
                <td>
                  {r.proposedBy}
                  <div className="muted small">{formatTime(r.submittedAt)}</div>
                </td>
                <td>{r.reason}</td>
                <td>{r.diff.slice(0, 2).join('；')}</td>
                <td className="num">{percent(r.maxChange)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}

/**
 * The data steward's queue: metric caliber changes to review, caliber and alias proposals from
 * conversations, and the answers users rated down.
 */
export function StewardView({
  onAsk,
  onOpenMetric,
}: { onAsk?: (question: string) => void; onOpenMetric?: (key: string) => void } = {}) {
  const [cards, setCards] = useState<SettlementCard[]>([])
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
    <main className="steward">
      <h2>口径治理</h2>
      {error && <p role="alert">{error}</p>}
      {!error && <MetricReviews onOpenMetric={onOpenMetric} />}
      <h3>对话沉淀卡片</h3>
      {cards.length === 0 && <p>暂无待处理的沉淀卡片。</p>}
      <ul className="cards">
        {cards.map((c) => (
          <li key={c.id} className="card" aria-label={c.title}>
            <h3>{c.title}</h3>
            <p>
              状态：<strong>{STATUS[c.status] ?? c.status}</strong> · 提出人 {c.proposedBy}
            </p>
            <p className="evidence">来源：{c.evidence}</p>
            {c.replay && <p>回放：最大变化 {(c.replay.maxAbsChange * 100).toFixed(2)}%</p>}
            {c.status === 'PENDING' && (
              <>
                <button type="button" onClick={() => void act(c.id, 'confirm')}>
                  确认
                </button>
                <button type="button" onClick={() => void act(c.id, 'reject')}>
                  驳回
                </button>
              </>
            )}
            {c.status === 'VERIFYING' && (
              <button type="button" onClick={() => void act(c.id, 'activate')}>
                发布生效
              </button>
            )}
            {c.status === 'ACTIVE' && (
              <button type="button" onClick={() => void act(c.id, 'rollback')}>
                回滚
              </button>
            )}
          </li>
        ))}
      </ul>
      {!error && <FeedbackList onAsk={onAsk} />}
    </main>
  )
}
