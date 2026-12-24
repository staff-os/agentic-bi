import { changeText, formatTime, type SyncRunView, type SyncSummary } from '../../lib/datasource'

/** What the latest sync broke, and which tables and columns last changed. */
export function SyncResult({
  run,
  summary,
}: {
  run: SyncRunView | null
  summary?: SyncSummary | null
}) {
  const affected = run?.affected ?? []
  const changes = summary?.changes ?? []
  const failed = run?.state === 'FAILED'
  if (!failed && affected.length === 0 && changes.length === 0) return null
  return (
    <section
      className={failed || affected.length > 0 ? 'bi-sync-result failed' : 'bi-sync-result'}
      aria-label="同步结果"
    >
      {failed && (
        <p>
          <strong>最近一次同步失败</strong>{' '}
          <span className="bi-num">{formatTime(run.finishedAt ?? run.startedAt)}</span>
          {run.message && `：${run.message}`}
        </p>
      )}
      {affected.length > 0 && (
        <>
          <p>
            <strong>{affected.length} 个已发布数据集受影响</strong>，请检查后重新发布。
          </p>
          <ul aria-label="受影响的数据集">
            {affected.map((a) => (
              <li key={a.dataset}>
                <strong>{a.name}</strong> <span className="mono muted">{a.dataset}</span>
                <ul>
                  {a.problems.map((p) => (
                    <li key={p}>{p}</li>
                  ))}
                </ul>
              </li>
            ))}
          </ul>
        </>
      )}
      {changes.length > 0 && (
        <details>
          <summary>
            最近一次结构变更 <span className="bi-num">{formatTime(summary?.changedAt)}</span>
            {`（${changes.length} 张表）`}
          </summary>
          <ul aria-label="结构变更">
            {changes.map((c) => (
              <li key={c.table}>{changeText(c)}</li>
            ))}
          </ul>
        </details>
      )}
    </section>
  )
}
