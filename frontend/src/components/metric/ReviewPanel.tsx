import { useState } from 'react'
import { ImpactPanel } from '../ImpactPanel'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import { USE_LABEL, versionOf, type CaliberVersion, type MetricDetail } from '../../lib/metrics'
import { ReplayTable } from './ReplayTable'

/** A version under review: what changes, the test run saved at submission, and the decision. */
export function ReviewPanel({
  detail,
  version,
  onDecided,
  compare,
}: {
  compare?: boolean
  detail: MetricDetail
  version: CaliberVersion
  onDecided: (message: string) => void
}) {
  const [comment, setComment] = useState('')
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const isNew = detail.current === null
  const counts = Object.entries(
    detail.uses.reduce<Record<string, number>>((acc, u) => {
      acc[u.kind] = (acc[u.kind] ?? 0) + 1
      return acc
    }, {}),
  )
  const impact = [
    ...counts.map(([k, n]) => `${USE_LABEL[k] ?? k} ${n} 个`),
    ...(detail.verifiedQuestions.length
      ? [`已验证问句 ${detail.verifiedQuestions.length} 条（批准后标记为待复核）`]
      : []),
    ...(detail.composites.length
      ? [`复合指标 ${detail.composites.map((c) => c.name).join('、')}`]
      : []),
  ]

  const decide = async (what: 'approve' | 'reject') => {
    if (what === 'reject' && !comment.trim()) {
      setError('驳回时请填写评审意见')
      return
    }
    setBusy(what)
    setError(null)
    try {
      if (what === 'approve') {
        const result = await api.metrics.approve(detail.key, version.version, comment.trim())
        if (result.status === 'REVIEW') {
          onDecided('已记录批准意见，请查看审批进度和生效时间')
          return
        }
        onDecided(`已批准 ${version.caliberId}，现在是「${detail.name}」的当前口径`)
      } else {
        await api.metrics.reject(detail.key, version.version, comment.trim())
        onDecided(`已驳回 ${version.caliberId}，已通知 ${version.proposedBy ?? '提交人'}`)
      }
    } catch (e) {
      setError((e as Error).message)
      setBusy(null)
    }
  }

  return (
    <section className="review-panel" aria-labelledby="review-title">
      <h3 id="review-title">
        {detail.name} v{version.version} 待评审
        {isNew && <span className="badge warn-badge">新指标</span>}
      </h3>
      <p className="muted">
        {version.proposedBy} 提交于 {formatTime(version.submittedAt)} · 原因：{version.reason}
      </p>
      {compare && (
        <div className="bi-review-comparison">
          <div>
            <h4>当前口径 {detail.current && 'v' + detail.current.version}</h4>
            <p>{detail.current?.text ?? '新指标，暂无当前口径'}</p>
          </div>
          <div>
            <h4>待审口径 v{version.version}</h4>
            <p>{version.text}</p>
          </div>
        </div>
      )}
      <dl className="kv">
        {!compare && (
          <>
            <dt>新口径</dt>
            <dd>{version.text}</dd>
          </>
        )}
        <dt>适用日期</dt>
        <dd>{version.applies}</dd>
        <dt>差异</dt>
        <dd>
          <ul className="plain">
            {version.diff.map((d) => (
              <li key={d}>{d}</li>
            ))}
          </ul>
        </dd>
        {impact.length > 0 && (
          <>
            <dt>影响</dt>
            <dd>{impact.join('、')}</dd>
          </>
        )}
      </dl>
      <ImpactPanel
        key={version.caliberId}
        target={{ type: 'metric', key: detail.key, version: version.version }}
      />
      {version.replay && (
        <div className="min-w-0 overflow-x-auto">
          <h4>试算（提交时）</h4>
          <ReplayTable
            replay={version.replay}
            format={detail.format}
            unit={detail.unit}
            beforeLabel={`当前 ${versionOf(detail.current?.caliberId ?? null)}`}
            afterLabel={`v${version.version}`}
            dimensionName={
              detail.editor?.dimensions.find((d) => d.key === version.replay?.dimension)?.name
            }
          />
        </div>
      )}
      {detail.actions.review ? (
        <>
          <div className="field">
            <label htmlFor="review-comment">评审意见（驳回时必填）</label>
            <textarea
              id="review-comment"
              rows={2}
              maxLength={500}
              value={comment}
              onChange={(e) => setComment(e.target.value)}
            />
          </div>
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
          <div className="actions">
            <button
              type="button"
              className="primary"
              disabled={busy !== null}
              onClick={() => void decide('approve')}
            >
              {busy === 'approve' ? '生效中…' : '批准并生效'}
            </button>
            <button
              type="button"
              className="danger"
              disabled={busy !== null}
              onClick={() => void decide('reject')}
            >
              驳回
            </button>
          </div>
        </>
      ) : (
        detail.actions.note && <p className="note">{detail.actions.note}</p>
      )}
    </section>
  )
}
