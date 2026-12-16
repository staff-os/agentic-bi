import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  MESSAGE_KIND_LABEL,
  shortTime,
  type InboxMessage,
  type MessageAction,
  type MessageBlock,
  type MessageKind,
} from '../../lib/monitor'

/** The caller's messages from subscriptions, alerts and the platform. */
export function InboxView({
  onAsk,
  onOpenDashboard,
  onOpenItem,
  onOpenDataset,
  onOpenMetric,
  onRead,
}: {
  onAsk: (question: string) => void
  onOpenDashboard: (id: string) => void
  onOpenDataset: (key: string) => void
  onOpenMetric: (key: string) => void
  onOpenItem: (id: string) => void
  /** Called after messages were marked read, so the unread count can refresh. */
  onRead: () => void
}) {
  const [kind, setKind] = useState<MessageKind | ''>('')
  const [messages, setMessages] = useState<InboxMessage[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.inbox.list(kind || undefined).then(setMessages, (e: Error) => setError(e.message))
  }, [kind])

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
    else if (a.kind === 'open_dataset') onOpenDataset(a.target)
    else if (a.kind === 'open_metric') onOpenMetric(a.target)
    else onOpenItem(a.target)
  }

  const unread = (messages ?? []).filter((m) => !m.readAt).length

  return (
    <section className="inbox" aria-label="消息">
      <div className="page-head">
        <h2>消息</h2>
        <select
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
        </select>
        <div className="head-actions">
          <button type="button" disabled={unread === 0} onClick={() => void readAll()}>
            全部标为已读
          </button>
        </div>
      </div>
      {error && <p role="alert">{error}</p>}
      {messages === null && !error && <p role="status">加载中…</p>}
      {messages && messages.length === 0 && (
        <p className="empty">没有消息。订阅看板或设置告警后，推送会出现在这里；消息保留 90 天。</p>
      )}
      <ul className="messages">
        {(messages ?? []).map((m) => (
          <li key={m.id}>
            <article className={m.readAt ? 'message' : 'message unread'} aria-label={m.title}>
              <div className="message-head">
                <span className="dot" aria-label={m.readAt ? '已读' : '未读'}>
                  {m.readAt ? '○' : '●'}
                </span>
                <h3>{m.title}</h3>
                <time dateTime={m.createdAt}>{shortTime(m.createdAt)}</time>
              </div>
              {m.body.blocks.map((b, i) => (
                <Block key={i} block={b} />
              ))}
              {(m.body.actions.length > 0 || !m.readAt) && (
                <div className="row-actions">
                  {m.body.actions.map((a) => (
                    <button
                      type="button"
                      key={a.kind + a.target}
                      className={a.kind === 'ask' ? 'primary' : undefined}
                      onClick={() => follow(m, a)}
                    >
                      {a.label}
                    </button>
                  ))}
                  {!m.readAt && (
                    <button type="button" className="link" onClick={() => void markRead(m)}>
                      标为已读
                    </button>
                  )}
                </div>
              )}
            </article>
          </li>
        ))}
      </ul>
    </section>
  )
}

function Block({ block }: { block: MessageBlock }) {
  if (block.type === 'table') {
    return (
      <div className="message-block">
        <p className="block-title">{block.title}</p>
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
                  <td key={j}>{cell}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    )
  }
  return (
    <p className={`message-block ${block.type}`}>
      {block.title && <span className="block-title">{block.title}</span>}
      {block.title && block.text ? '：' : ''}
      {block.text}
    </p>
  )
}
