import { Alert } from '@heroui/react'
import { ChevronRight, MessageSquareText } from 'lucide-react'
import { Fragment, useState } from 'react'
import { reasonLabel, shortTime, type AnswerFeedback } from '../../lib/conversation'
import type { VerifiedQuestion } from '../../lib/verified'
import { BiSelect } from '../ui'
import { CorrectionDialog } from '../VerifiedQuestions'

export function FeedbackList({
  initial,
  onAsk,
  rows,
  error,
}: {
  initial: string
  onAsk?: (q: string) => void
  rows?: AnswerFeedback[]
  error: string
}) {
  const [expanded, expand] = useState<string | null>(initial || null)
  const [search, setSearch] = useState('')
  const [reason, setReason] = useState('')
  const filtered = rows?.filter(
    (f) =>
      (!reason || reasonLabel(f.reason) === reason) &&
      [f.owner, f.question, f.standalone, f.understood, f.comment].some((s) =>
        s?.toLowerCase().includes(search.trim().toLowerCase()),
      ),
  )
  const [correcting, setCorrecting] = useState<AnswerFeedback | null>(null)
  const [published, setPublished] = useState<VerifiedQuestion[]>([])
  return (
    <section aria-labelledby="qa-feedback" className="bi-steward-box flex p-4 flex-col gap-3">
      <h3
        id="qa-feedback"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <MessageSquareText className="h-4 w-4 text-foreground" aria-hidden="true" />
        <span>问数反馈（近 30 天差评）</span>
      </h3>
      {!rows && !error && <p role="status">正在读取问数反馈…</p>}
      {rows && rows.length > 0 && (
        <div className="bi-inline-row flex-wrap">
          <input
            type="search"
            className="bi-input min-w-0 flex-1"
            aria-label="搜索问数反馈"
            placeholder="搜索问题、提问人或说明"
            value={search}
            onChange={(e) => {
              setSearch(e.target.value)
              expand(null)
            }}
          />
          <BiSelect
            aria-label="反馈原因"
            value={reason}
            onChange={(e) => {
              setReason(e.target.value)
              expand(null)
            }}
          >
            <option value="">全部原因</option>
            {[...new Set(rows.map((f) => reasonLabel(f.reason)))].map((r) => (
              <option key={r}>{r}</option>
            ))}
          </BiSelect>
          <span className="bi-num text-xs text-muted">共 {filtered?.length} 条</span>
        </div>
      )}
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
      {rows && rows.length > 0 && !filtered?.length && (
        <p className="text-sm text-muted">没有匹配的反馈。</p>
      )}
      {filtered && filtered.length > 0 && (
        <div className="bi-table-wrap">
          <table className="feedback-table bi-table" aria-label="问数反馈">
            <thead>
              <tr>
                <th scope="col">用户问题</th>
                <th scope="col">反馈原因</th>
                <th scope="col">时间</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {filtered.map((f, i) => {
                const id = f.sessionId + '-' + f.seq
                const open = expanded === null ? i === 0 : expanded === id
                return (
                  <Fragment key={id}>
                    <tr className={open ? 'bi-feedback-active' : ''}>
                      <td>
                        <button
                          type="button"
                          className="bi-feedback-button"
                          aria-expanded={open}
                          onClick={() => expand(open ? '' : id)}
                        >
                          <ChevronRight size={14} className="mt-1 shrink-0" aria-hidden />
                          <span>
                            <strong>{f.question}</strong>
                            {f.question !== f.standalone && (
                              <span className="source text-muted">（即「{f.standalone}」）</span>
                            )}
                            <span className="block text-xs text-muted">{f.owner}</span>
                          </span>
                        </button>
                      </td>
                      <td className="whitespace-nowrap text-xs">{reasonLabel(f.reason)}</td>
                      <td className="bi-num whitespace-nowrap text-xs text-muted">
                        {shortTime(f.updatedAt)}
                      </td>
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
                    {open && (
                      <tr>
                        <td colSpan={4}>
                          <div className="bi-feedback-explanation">
                            <div>
                              <strong>理解为</strong>
                              <p>{f.understood || '—'}</p>
                            </div>
                            <div>
                              <strong>用户说明</strong>
                              <p>{f.comment || '未填写说明'}</p>
                            </div>
                          </div>
                        </td>
                      </tr>
                    )}
                  </Fragment>
                )
              })}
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
          }}
        />
      )}
    </section>
  )
}
