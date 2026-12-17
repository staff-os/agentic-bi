import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { shortTime } from '../../lib/conversation'
import type { InboxMessage } from '../../lib/monitor'
import type { SessionInfo } from '../../lib/types'
import { SessionMenu } from './SessionMenu'

/** Pages of the personal space. */
export type MinePage = 'chat' | 'analysis' | 'dashboard' | 'monitor' | 'data' | 'inbox'

const ENTRIES: [MinePage, string, string][] = [
  ['analysis', '我的分析', '▤'],
  ['dashboard', '我的看板', '▦'],
  ['monitor', '我的订阅', '◷'],
  ['data', '我的数据', '◫'],
]

/** Recent pushes listed under 历史记录. */
const RECENT_MESSAGES = 20

/**
 * The personal space's side bar: a new task, the 我的 pages, and the history of conversations and
 * pushed messages.
 */
export function Sidebar({
  page,
  onNavigate,
  sessions,
  current,
  onNewTask,
  onOpenSession,
  onSessionChanged,
  onSessionDeleted,
  unread,
  collapsed,
  onToggle,
}: {
  page: MinePage
  onNavigate: (page: MinePage) => void
  sessions: SessionInfo[]
  current: string | null
  onNewTask: () => void
  onOpenSession: (id: string) => void
  onSessionChanged: (s: SessionInfo) => void
  onSessionDeleted: (id: string) => void
  unread: number
  collapsed: boolean
  onToggle: () => void
}) {
  const [history, setHistory] = useState<'tasks' | 'pushes'>('tasks')
  const [messages, setMessages] = useState<InboxMessage[] | null>(null)

  useEffect(() => {
    if (history !== 'pushes') return
    api.inbox.list().then(
      (list) => setMessages(list.slice(0, RECENT_MESSAGES)),
      () => setMessages([]),
    )
  }, [history, unread])

  return (
    <aside className={collapsed ? 'sidebar collapsed' : 'sidebar'} aria-label="我的">
      <button
        type="button"
        className="ghost collapse"
        aria-label={collapsed ? '展开侧栏' : '收起侧栏'}
        aria-expanded={!collapsed}
        onClick={onToggle}
      >
        {collapsed ? '»' : '«'}
      </button>
      <nav aria-label="我的导航">
        <button
          type="button"
          className="new-task"
          aria-current={page === 'chat' && current === null ? 'page' : undefined}
          onClick={onNewTask}
        >
          <span aria-hidden="true">⊕</span>
          <span className="label">新建任务</span>
        </button>
        {ENTRIES.map(([key, label, icon]) => (
          <button
            type="button"
            key={key}
            aria-current={page === key ? 'page' : undefined}
            title={collapsed ? label : undefined}
            onClick={() => onNavigate(key)}
          >
            <span aria-hidden="true">{icon}</span>
            <span className="label">{label}</span>
          </button>
        ))}
      </nav>
      {!collapsed && (
        <section className="history" aria-label="历史记录">
          <h2>历史记录</h2>
          <div className="segmented" role="group" aria-label="历史类型">
            <button
              type="button"
              aria-pressed={history === 'tasks'}
              onClick={() => setHistory('tasks')}
            >
              任务
            </button>
            <button
              type="button"
              aria-pressed={history === 'pushes'}
              onClick={() => setHistory('pushes')}
            >
              推送
              {unread > 0 && <span className="count">{unread > 99 ? '99+' : unread}</span>}
            </button>
          </div>
          {history === 'tasks' && (
            <nav aria-label="会话列表">
              {sessions.length === 0 && <p className="muted">还没有对话</p>}
              <ul>
                {sessions.map((s) => (
                  <li key={s.id} className={s.id === current ? 'active' : undefined}>
                    <button
                      type="button"
                      className="session"
                      aria-current={s.id === current && page === 'chat' ? 'true' : undefined}
                      onClick={() => onOpenSession(s.id)}
                    >
                      {s.pinned && (
                        <span className="pin" aria-label="已置顶">
                          📌
                        </span>
                      )}
                      {s.title}
                    </button>
                    <SessionMenu
                      session={s}
                      onChanged={onSessionChanged}
                      onDeleted={onSessionDeleted}
                    />
                  </li>
                ))}
              </ul>
            </nav>
          )}
          {history === 'pushes' && (
            <ul className="pushes" aria-label="最近推送">
              {messages === null && <li className="muted">加载中…</li>}
              {messages?.length === 0 && <li className="muted">还没有推送</li>}
              {messages?.map((m) => (
                <li key={m.id}>
                  <button
                    type="button"
                    className={m.readAt ? 'session' : 'session unread'}
                    onClick={() => onNavigate('inbox')}
                  >
                    {m.title}
                    <time dateTime={m.createdAt}>{shortTime(m.createdAt)}</time>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </section>
      )}
    </aside>
  )
}
