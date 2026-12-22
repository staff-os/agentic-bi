import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  acceptFinding,
  findingText,
  openFindings,
  type DatasetReview,
  type ReviewFinding,
} from '../../lib/datasetAssist'
import { formatTime } from '../../lib/datasource'
import type { EditorContext } from './DatasetEditor'

const SHOWN = 10

/** Differences between the published dataset and its data, each taken into the draft or ignored. */
export function ReviewPanel({ ctx }: { ctx: EditorContext }) {
  const { datasetKey, draft, setDraft, view } = ctx
  const [review, setReview] = useState<DatasetReview | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [done, setDone] = useState(false)
  const [all, setAll] = useState(false)

  useEffect(() => {
    let live = true
    api.datasets.review(datasetKey).then(
      (r) => live && setReview(r),
      (e: Error) => live && setError(e.message),
    )
    return () => {
      live = false
    }
  }, [datasetKey, view.version])

  const run = (work: Promise<DatasetReview>, checked: boolean) => {
    setBusy(true)
    setError(null)
    setDone(false)
    work
      .then(
        (r) => {
          setReview(r)
          setDone(checked)
        },
        (e: Error) => setError(e.message),
      )
      .finally(() => setBusy(false))
  }
  const ignore = (findings: ReviewFinding[]) =>
    run(
      api.datasets.ignoreFindings(
        datasetKey,
        findings.map((f) => f.id),
      ),
      false,
    )

  const open = openFindings(draft, review?.findings ?? [])
  const shown = all ? open : open.slice(0, SHOWN)
  return (
    <section className="bi-review" aria-label="数据变化">
      <div className="bi-inline-row">
        <strong>{open.length > 0 ? `数据有 ${open.length} 处变化需要复核` : '数据变化'}</strong>
        <span className="muted">
          {review?.checkedAt
            ? `每天自动检查，上次检查 ${formatTime(review.checkedAt)}`
            : '每天自动检查字段类型和维度取值，还没有完成过检查'}
        </span>
        <button
          type="button"
          disabled={busy}
          onClick={() => run(api.datasets.checkReview(datasetKey), true)}
        >
          {busy ? '检查中…' : '立即检查'}
        </button>
        {open.length > 1 && (
          <button type="button" disabled={busy} onClick={() => ignore(open)}>
            全部忽略
          </button>
        )}
      </div>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {done && open.length === 0 && (
        <p role="status" className="muted">
          检查完成，字段类型和已登记的取值与数据一致。
        </p>
      )}
      {open.length > 0 && (
        <>
          <ul className="plain" aria-label="待复核的变化">
            {shown.map((f) => (
              <li key={f.id} className="bi-inline-row">
                <span>{findingText(f)}</span>
                <button
                  type="button"
                  className="link"
                  aria-label={`${f.kind === 'TYPE' ? '更新类型' : '加入取值'}：${f.kind === 'TYPE' ? f.name : f.now}`}
                  onClick={() => setDraft(acceptFinding(draft, f))}
                >
                  {f.kind === 'TYPE' ? '更新类型' : '加入取值'}
                </button>
                <button
                  type="button"
                  className="link"
                  disabled={busy}
                  aria-label={`忽略：${findingText(f)}`}
                  onClick={() => ignore([f])}
                >
                  忽略
                </button>
              </li>
            ))}
          </ul>
          {open.length > SHOWN && !all && (
            <button type="button" className="link" onClick={() => setAll(true)}>
              显示全部 {open.length} 处
            </button>
          )}
          <p className="muted">
            加入或更新后需要保存并重新发布才会生效。类型变化后，请核对用到该字段的指标和过滤条件。
          </p>
        </>
      )}
    </section>
  )
}
