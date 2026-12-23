import { Button, Spinner } from '@heroui/react'
import { useEffect, useState } from 'react'
import { api, type MailStatus, type ReportRun, type ReportText } from '../../lib/api'
import { shortTime } from '../../lib/monitor'
import { DELIVERY_STATE, byChannel, channelLabel } from '../../lib/reports'
import { BiDialog } from '../ui'

/** The runs of a schedule, each with how every channel did. */
export function ReportRuns({
  me,
  runs,
  messages,
  busy,
  onRetry,
}: {
  me: string
  runs: ReportRun[]
  messages: MailStatus[]
  busy: boolean
  onRetry: (id: number) => void
}) {
  const [open, setOpen] = useState<string | null>(null)
  // 升级前的邮件没有所属运行，单独列出。
  const earlier = messages.filter((m) => !m.reportId)
  return (
    <div className="flex flex-col gap-2 border-t border-separator pt-3 text-xs" role="status">
      <h4>运行与投递</h4>
      {!runs.length && <p>暂无运行记录</p>}
      <ul className="m-0 flex list-none flex-col gap-3 p-0">
        {runs.map((run, i) => {
          const own = run.reportId ? messages.filter((m) => m.reportId === run.reportId) : []
          return (
            <li key={run.firedAt + String(i)} className="flex min-w-0 flex-col gap-1.5">
              <div className="flex flex-wrap items-center gap-2">
                <span className="bi-num break-words">
                  {shortTime(run.firedAt)} · {DELIVERY_STATE[run.status]} · {run.detail}
                </span>
                {run.reportId && (
                  <Button size="sm" variant="ghost" onPress={() => setOpen(run.reportId ?? null)}>
                    查看全文
                  </Button>
                )}
              </div>
              {byChannel(own).map((g) => (
                <details
                  key={g.channel}
                  open={g.failed || g.messages.length === 1}
                  className="border-l border-separator pl-3"
                >
                  <summary className="bi-num cursor-pointer">
                    {g.label} · {g.summary}
                  </summary>
                  {g.messages.map((m) => (
                    <Message key={m.id} message={m} busy={busy} onRetry={onRetry} />
                  ))}
                </details>
              ))}
              {run.recipients && run.recipients.length > 0 && (
                <ul
                  aria-label="各接收人的结果"
                  className="m-0 flex list-none flex-col gap-1.5 border-l border-separator p-0 pl-3"
                >
                  {run.recipients.map((r) => (
                    <li key={r.user} className="flex min-w-0 flex-col gap-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="break-words">
                          {r.user} · {DELIVERY_STATE[r.state]}
                          {r.detail && ' · ' + r.detail}
                        </span>
                        {r.reportId && r.user === me && (
                          <Button
                            size="sm"
                            variant="ghost"
                            onPress={() => setOpen(r.reportId ?? null)}
                          >
                            查看我的周报
                          </Button>
                        )}
                      </div>
                      {messages
                        .filter((m) => r.reportId && m.reportId === r.reportId)
                        .map((m) => (
                          <Message key={m.id} message={m} busy={busy} onRetry={onRetry} />
                        ))}
                    </li>
                  ))}
                </ul>
              )}
            </li>
          )
        })}
      </ul>
      {earlier.length > 0 && (
        <>
          <h4>较早的邮件投递</h4>
          {earlier.map((m) => (
            <Message key={m.id} message={m} busy={busy} onRetry={onRetry} />
          ))}
        </>
      )}
      {open && <ReportDialog id={open} onClose={() => setOpen(null)} />}
    </div>
  )
}

function Message({
  message: m,
  busy,
  onRetry,
}: {
  message: MailStatus
  busy: boolean
  onRetry: (id: number) => void
}) {
  return (
    <div className="bi-num mt-1 flex flex-wrap items-center gap-2 text-muted">
      <span>
        {[channelLabel(m.channel), m.recipient].filter(Boolean).join(' ')} ·{' '}
        {shortTime(m.createdAt)} · {DELIVERY_STATE[m.state]} · 尝试 {m.attempts} 次 {m.error}{' '}
        {m.sentAt && '对方已接收 ' + shortTime(m.sentAt)}{' '}
        {m.state === 'RETRY' && '下次 ' + shortTime(m.nextAt)}
      </span>
      {m.state === 'FAILED' && (
        <Button size="sm" isDisabled={busy} onPress={() => onRetry(m.id)}>
          重新投递
        </Button>
      )}
    </div>
  )
}

/** A delivered report in full, e.g. from the link in an enterprise message. */
export function ReportDialog({ id, onClose }: { id: string; onClose: () => void }) {
  const [report, setReport] = useState<ReportText | null>(null)
  const [error, setError] = useState('')
  useEffect(() => {
    let active = true
    api.schedules.report(id).then(
      (r) => {
        if (active) setReport(r)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [id])
  return (
    <BiDialog
      wide
      title={report?.title ?? '经营周报'}
      ariaLabel="周报全文"
      subtitle={
        report ? `${shortTime(report.firedAt)} 生成 · 按 ${report.owner} 的数据权限计算` : undefined
      }
      onClose={onClose}
    >
      {error && (
        <p role="alert" className="m-0 text-sm text-danger">
          {error}
        </p>
      )}
      {!report && !error && (
        <p role="status" className="m-0 flex items-center gap-2 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {report && (
        <p className="bi-num m-0 text-sm leading-relaxed break-words whitespace-pre-wrap">
          {report.body}
        </p>
      )}
    </BiDialog>
  )
}
