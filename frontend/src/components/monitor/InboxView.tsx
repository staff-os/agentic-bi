import { Alert, Button, Card, Spinner } from '@heroui/react'
import { Bell, CheckCheck } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { Rating } from '../../lib/automation'
import {
  MESSAGE_KIND_LABEL,
  shortTime,
  type InboxMessage,
  type MessageAction,
  type MessageBlock,
  type MessageKind,
} from '../../lib/monitor'
import { AccessPanel } from '../permission/AccessPanel'
import { BiSelect, EmptyState, PageHeader } from '../ui'

/** The caller's messages from subscriptions, alerts and the platform. */
export function InboxView({
  revision,
  onAsk,
  onOpenDashboard,
  onOpenItem,
  onOpenIncident,
  onOpenDataset,
  onOpenDataSource,
  onOpenMetric,
  onRead,
}: {
  revision: number
  onAsk: (question: string) => void
  onOpenDashboard: (id: string) => void
  onOpenDataset: (key: string) => void
  onOpenDataSource: (key: string) => void
  onOpenMetric: (key: string) => void
  onOpenItem: (id: string) => void
  onOpenIncident: (id: string) => void
  /** Called after messages were marked read, so the unread count can refresh. */
  onRead: () => void
}) {
  const [kind, setKind] = useState<MessageKind | ''>('')
  const [messages, setMessages] = useState<InboxMessage[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  /** 本人可以评价的自动分析，未列出的已过期 */
  const [ratings, setRatings] = useState<Record<string, Rating | null>>({})
  /** 从到期提醒进入时，展开申请面板并选好用户组 */
  const [renew, setRenew] = useState<{ group: string; n: number } | null>(null)

  useEffect(() => {
    // 切换筛选或收到新的刷新通知后，旧请求即使晚返回也不能覆盖当前列表。
    let active = true
    api.inbox.list(kind || undefined).then(
      (items) => {
        if (!active) return
        setMessages(items)
        setError(null)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [kind, revision])

  const rateable = (messages ?? []).some((m) =>
    m.body.actions.some((a) => a.kind === 'rate_analysis'),
  )
  useEffect(() => {
    if (!rateable) return
    let active = true
    api.monitor.analyses().then(
      (all) => {
        if (active) setRatings(Object.fromEntries(all.map((a) => [a.finding, a.rating ?? null])))
      },
      () => undefined,
    )
    return () => {
      active = false
    }
  }, [rateable, revision])

  const rate = async (finding: string, rating: Rating) => {
    try {
      await api.monitor.rate(finding, rating)
      setRatings((all) => ({ ...all, [finding]: rating }))
      setError(null)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const markRead = async (m: InboxMessage) => {
    if (m.readAt) return
    try {
      await api.inbox.read(m.id)
      const at = new Date().toISOString()
      setMessages((all) => (all ?? []).map((x) => (x.id === m.id ? { ...x, readAt: at } : x)))
      onRead()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const readAll = async () => {
    try {
      await api.inbox.readAll()
      const at = new Date().toISOString()
      setMessages((all) => (all ?? []).map((x) => (x.readAt ? x : { ...x, readAt: at })))
      onRead()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const follow = (m: InboxMessage, a: MessageAction) => {
    void markRead(m)
    if (a.kind === 'ask') onAsk(a.target)
    else if (a.kind === 'open_dashboard') onOpenDashboard(a.target)
    else if (a.kind === 'open_incident') onOpenIncident(a.target)
    else if (a.kind === 'open_dataset') onOpenDataset(a.target)
    else if (a.kind === 'open_datasource') onOpenDataSource(a.target)
    else if (a.kind === 'open_metric') onOpenMetric(a.target)
    else if (a.kind === 'renew_access') setRenew((r) => ({ group: a.target, n: (r?.n ?? 0) + 1 }))
    else onOpenItem(a.target)
  }

  const unread = (messages ?? []).filter((m) => !m.readAt).length

  return (
    <section className="inbox flex w-full flex-col gap-4" aria-label="消息">
      <PageHeader
        title="消息"
        actions={
          <div className="head-actions flex flex-wrap items-center gap-2">
            <BiSelect
              size="sm"
              aria-label="消息类型"
              value={kind}
              onChange={(e) => setKind(e.target.value as MessageKind | '')}
            >
              <option value="">全部</option>
              {(Object.keys(MESSAGE_KIND_LABEL) as MessageKind[]).map((k) => (
                <option key={k} value={k}>
                  {MESSAGE_KIND_LABEL[k]}
                </option>
              ))}
            </BiSelect>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              isDisabled={unread === 0}
              onPress={() => void readAll()}
            >
              <CheckCheck className="h-3.5 w-3.5" aria-hidden="true" />
              <span>全部标为已读</span>
            </Button>
          </div>
        }
      />

      <AccessPanel key={renew?.n} preset={renew?.group} />
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {messages === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {messages && messages.length === 0 && (
        <EmptyState
          icon={<Bell className="h-5 w-5" aria-hidden="true" />}
          title="没有消息。"
          description="订阅看板或设置告警后，推送会出现在这里；消息保留 90 天。"
        />
      )}

      <ul className="messages m-0 flex list-none flex-col gap-3 p-0">
        {(messages ?? []).map((m) => (
          <li key={m.id}>
            <Card
              className={`rounded-2xl border p-5 shadow-xs transition-colors ${
                m.readAt ? 'border-border bg-surface' : 'border-accent/35 bg-surface shadow-sm'
              }`}
            >
              <article
                className={
                  m.readAt ? 'message flex flex-col gap-3' : 'message unread flex flex-col gap-3'
                }
                aria-label={m.title}
              >
                <div className="message-head flex items-center gap-2.5">
                  <span
                    role="img"
                    className={`dot inline-block h-2 w-2 shrink-0 rounded-full ${
                      m.readAt ? 'bg-border' : 'bg-accent'
                    }`}
                    aria-label={m.readAt ? '已读' : '未读'}
                  />
                  <h3 className="m-0 flex-1 text-sm font-semibold text-foreground">{m.title}</h3>
                  <time dateTime={m.createdAt} className="bi-num text-xs text-muted">
                    {shortTime(m.createdAt)}
                  </time>
                </div>

                {m.body.blocks.map((b, i) => (
                  <Block key={i} block={b} />
                ))}

                {m.body.actions
                  .filter((a) => a.kind === 'rate_analysis' && a.target in ratings)
                  .map((a) => (
                    <AnalysisRating
                      key={a.target}
                      value={ratings[a.target] ?? null}
                      onRate={(r) => void rate(a.target, r)}
                    />
                  ))}

                {(m.body.actions.length > 0 || !m.readAt) && (
                  <div className="row-actions flex flex-wrap items-center gap-2 border-t border-separator/70 pt-3">
                    {m.body.actions
                      .filter((a) => a.kind !== 'rate_analysis')
                      .map((a) => (
                        <Button
                          type="button"
                          key={a.kind + a.target}
                          variant={a.kind === 'ask' ? 'primary' : 'secondary'}
                          size="sm"
                          className={a.kind === 'ask' ? 'primary' : undefined}
                          onPress={() => follow(m, a)}
                        >
                          {a.label}
                        </Button>
                      ))}
                    {!m.readAt && (
                      <button
                        type="button"
                        className="link ml-auto cursor-pointer border-0 bg-transparent px-1.5 py-1 text-xs font-medium text-muted hover:text-accent"
                        onClick={() => void markRead(m)}
                      >
                        标为已读
                      </button>
                    )}
                  </div>
                )}
              </article>
            </Card>
          </li>
        ))}
      </ul>
    </section>
  )
}

/** 收件人评价自动分析的结论，可以改选。 */
function AnalysisRating({ value, onRate }: { value: Rating | null; onRate: (r: Rating) => void }) {
  const options: [Rating, string][] = [
    ['ACCURATE', '准确'],
    ['INACCURATE', '不准确'],
  ]
  return (
    <div
      role="group"
      aria-label="评价自动分析"
      className="flex flex-wrap items-center gap-2 text-xs text-muted"
    >
      <span>{value ? '已记录你的评价：' : '自动分析的结论准确吗？'}</span>
      {options.map(([key, label]) => (
        <Button
          key={key}
          type="button"
          size="sm"
          variant={value === key ? 'primary' : 'secondary'}
          aria-pressed={value === key}
          onPress={() => onRate(key)}
        >
          {label}
        </Button>
      ))}
    </div>
  )
}

function Block({ block }: { block: MessageBlock }) {
  if (block.type === 'table') {
    return (
      <div className="message-block flex flex-col gap-1.5">
        <p className="block-title m-0 text-xs font-semibold text-foreground">{block.title}</p>
        <div className="bi-table-wrap">
          <table className="grid compact" aria-label={block.title}>
            <thead>
              <tr>
                {(block.columns ?? []).map((c) => (
                  <th scope="col" key={c}>
                    {c}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {(block.rows ?? []).map((r, i) => (
                <tr key={i}>
                  {r.map((cell, j) => (
                    <td key={j} className="bi-num text-xs">
                      {cell}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    )
  }
  return (
    <p className={`message-block ${block.type} m-0 text-xs leading-relaxed text-foreground`}>
      {block.title && <span className="block-title font-semibold">{block.title}</span>}
      {block.title && block.text ? '：' : ''}
      <span>{block.text}</span>
    </p>
  )
}
