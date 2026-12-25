import { Button } from '@heroui/react'
import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import { formatTime } from '../lib/datasource'
import {
  differenceAdvice,
  formatDifferenceEntry,
  type QueryDifferencePattern,
  type QueryDifferenceReview,
} from '../lib/learning'

export type DifferenceLinks = {
  onOpenMetric?: (key: string) => void
  onOpenDataset?: (key: string) => void
  onOpenConcepts?: () => void
}

const STATES = { HANDLED: '已处理', IGNORED: '已忽略' }

/** 用户在分析中反复做的同类修改，由管理员跟进或忽略。 */
export function QueryDifferences({ onOpenMetric, onOpenDataset, onOpenConcepts }: DifferenceLinks) {
  const [patterns, setPatterns] = useState<QueryDifferencePattern[]>()
  const [reviews, setReviews] = useState<QueryDifferenceReview[]>([])
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const load = useCallback(
    () =>
      Promise.all([
        api.learning.listQueryDifferences(90, 30),
        api.learning.listQueryDifferenceReviews(),
      ]).then(
        ([open, done]) => {
          setPatterns(open)
          setReviews(done)
        },
        (e: Error) => setError(e.message),
      ),
    [],
  )
  useEffect(() => {
    void load()
  }, [load])

  const review = async (
    item: QueryDifferencePattern | QueryDifferenceReview,
    state: 'HANDLED' | 'IGNORED' | 'OPEN',
  ) => {
    setBusy(true)
    setError('')
    try {
      await api.learning.reviewQueryDifference(item, state)
      await load()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  const content = (item: QueryDifferencePattern | QueryDifferenceReview) =>
    item.changes.map((c, i) => <div key={i}>{formatDifferenceEntry(c)}</div>)
  const id = (item: QueryDifferencePattern | QueryDifferenceReview) =>
    [item.signature, item.datasetKey, item.metricKeys].join('|')

  return (
    <section
      aria-label="高频查询编辑差异"
      className="mt-2 flex min-w-0 flex-col gap-3 border-t border-separator pt-4"
    >
      <div>
        <strong className="text-sm">高频查询编辑差异</strong>
        <p className="mt-1 mb-0 text-xs leading-relaxed text-muted">
          近 90
          天，用户把回答「在分析中打开」后做的同类修改。只记录改了哪些指标、维度和条件，不含问句和过滤取值。
        </p>
      </div>
      {error && (
        <p className="m-0 text-sm text-danger" role="alert">
          {error}
        </p>
      )}
      {!patterns && !error && <p role="status">正在汇总编辑差异…</p>}
      {patterns?.length === 0 && (
        <p className="m-0 rounded-xl bg-surface-secondary px-4 py-3 text-xs text-muted">
          暂无待处理的编辑差异。
        </p>
      )}
      {patterns && patterns.length > 0 && (
        <div className="overflow-x-auto">
          <table aria-label="查询编辑差异模式" className="bi-table">
            <thead>
              <tr>
                <th>指标与数据集</th>
                <th>编辑内容与建议</th>
                <th>次数 / 人数</th>
                <th>最近记录</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {patterns.map((p) => (
                <tr key={id(p)}>
                  <td className="text-xs">
                    {p.metrics.map((m) => (
                      <div key={m.key}>
                        <button
                          type="button"
                          className="link"
                          onClick={() => onOpenMetric?.(m.key)}
                        >
                          {m.name}
                        </button>
                      </div>
                    ))}
                    <button
                      type="button"
                      className="link mono"
                      onClick={() => onOpenDataset?.(p.datasetKey)}
                    >
                      {p.datasetKey}
                    </button>
                  </td>
                  <td className="text-xs">
                    {content(p)}
                    <div className="mt-1 text-muted">
                      {differenceAdvice(p.changes)}
                      {p.changes.some((c) => c.kind.startsWith('METRIC_')) && (
                        <>
                          {' '}
                          <button type="button" className="link" onClick={onOpenConcepts}>
                            打开概念目录
                          </button>
                        </>
                      )}
                    </div>
                  </td>
                  <td className="bi-num">
                    {p.occurrences} 次 / {p.distinctUsers} 人
                  </td>
                  <td className="text-xs text-muted">{formatTime(p.latestAt)}</td>
                  <td>
                    <div className="flex flex-wrap gap-2">
                      <Button
                        size="sm"
                        variant="secondary"
                        isDisabled={busy}
                        onPress={() => void review(p, 'HANDLED')}
                      >
                        标记已处理
                      </Button>
                      <Button
                        size="sm"
                        variant="ghost"
                        isDisabled={busy}
                        onPress={() => void review(p, 'IGNORED')}
                      >
                        忽略
                      </Button>
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {reviews.length > 0 && (
        <details>
          <summary className="cursor-pointer text-xs text-muted">
            处理记录 · {reviews.length} 条
          </summary>
          <p className="my-2 text-xs text-muted">
            已处理的差异再次出现时会重新列出；已忽略的不再列出，直到恢复。
          </p>
          <ul aria-label="编辑差异处理记录" className="m-0 flex list-none flex-col gap-2 p-0">
            {reviews.map((r) => (
              <li
                key={id(r)}
                className="flex flex-wrap items-center justify-between gap-2 border-t border-separator pt-2 text-xs"
              >
                <div className="min-w-0 break-words">
                  {content(r)}
                  <div className="text-muted">
                    {STATES[r.state]} · {r.reviewedBy} · {formatTime(r.reviewedAt)}
                  </div>
                </div>
                <Button
                  size="sm"
                  variant="ghost"
                  isDisabled={busy}
                  onPress={() => void review(r, 'OPEN')}
                >
                  恢复
                </Button>
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  )
}
