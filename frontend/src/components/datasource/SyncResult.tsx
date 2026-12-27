import { useState, type ReactNode } from 'react'
import { History, ChevronRight } from 'lucide-react'
import { BiDialog } from '../ui'
import { LineageButton } from '../LineageCenter'
import { changeText, formatTime, type SyncRunView, type SyncSummary } from '../../lib/datasource'

/** What the latest sync broke, and which tables and columns last changed. */
export function SyncResult({
  sourceKey,
  run,
  summary,
  children,
}: {
  children: ReactNode
  sourceKey: string
  run: SyncRunView | null
  summary?: SyncSummary | null
}) {
  const affected = run?.affected ?? []
  const changes = summary?.changes ?? []
  const failed = run?.state === 'FAILED'
  const [open, setOpen] = useState(false)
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
                <LineageButton name={a.name} target={{ kind: 'dataset', key: a.dataset }} />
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
      <div className="bi-ds-status">
        {children}
        {changes.length > 0 && (
          <button type="button" className="bi-ds-link bi-ds-changes" onClick={() => setOpen(true)}>
            <History size={15} />
            结构变更
            <ChevronRight size={14} />
          </button>
        )}
      </div>
      {open && (
        <BiDialog
          title="最近一次结构变更"
          subtitle={formatTime(summary?.changedAt) + ' · ' + changes.length + ' 张表'}
          onClose={() => setOpen(false)}
        >
          <ul aria-label="结构变更">
            {changes.map((c) => (
              <li key={c.table}>
                {changeText(c)}
                <div className="flex flex-wrap gap-2">
                  <LineageButton
                    label="表血缘"
                    name={c.table}
                    target={{ kind: 'source', key: sourceKey, table: c.table }}
                  />
                  {c.columns
                    .filter((col) => col.kind !== 'ADDED')
                    .map((col) => (
                      <LineageButton
                        key={col.name}
                        label={'查看 ' + col.name + ' 的影响'}
                        name={c.table}
                        target={{
                          kind: 'source',
                          key: sourceKey,
                          table: c.table,
                          column: col.name,
                        }}
                      />
                    ))}
                </div>
              </li>
            ))}
          </ul>
        </BiDialog>
      )}
    </section>
  )
}
