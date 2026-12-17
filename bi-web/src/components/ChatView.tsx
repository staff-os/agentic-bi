import type { SemanticQuery } from '../lib/dashboard'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { api, followSession } from '../lib/api'
import { turnContext, type AskOptions, type SavedQuestion } from '../lib/conversation'
import type { SessionEvent, SessionInfo, TaskNode } from '../lib/types'
import { EventCard } from './EventCard'

const SUGGESTIONS = ['上周各大区GMV', '近8周GMV趋势', '为什么上周华东GMV下滑了']

/** Conversations: one session at a time, events streamed and resumed over SSE. */
export function ChatView({
  initialText = '',
  autoAsk = false,
  canBuildDashboards = false,
  onOpenDashboard,
  onOpenAnalysis,
}: {
  initialText?: string
  /** Ask initialText right away instead of only filling the box (e.g. 分析原因 from an alert). */
  autoAsk?: boolean
  /** Show 添加到看板 on answers (analysts, data stewards, admins). */
  canBuildDashboards?: boolean
  onOpenDashboard?: (id: string) => void
  /** Opens an answer's query in 分析. */
  onOpenAnalysis?: (query: SemanticQuery) => void
}) {
  const [sessions, setSessions] = useState<SessionInfo[]>([])
  const [current, setCurrent] = useState<string | null>(null)
  // Events are kept with the session they belong to, so switching sessions shows nothing stale.
  const [stream, setStream] = useState<{ sid: string | null; events: SessionEvent[] }>({
    sid: null,
    events: [],
  })
  const events = useMemo(() => (stream.sid === current ? stream.events : []), [stream, current])
  const [text, setText] = useState(initialText)
  const [error, setError] = useState<string | null>(null)
  const [saved, setSaved] = useState<SavedQuestion[]>([])
  const [managing, setManaging] = useState(false)

  useEffect(() => {
    api.sessions().then(setSessions, (e: Error) => setError(e.message))
  }, [])

  const loadSaved = useCallback(() => {
    api.questions.saved().then(setSaved, () => setSaved([]))
  }, [])
  useEffect(loadSaved, [loadSaved])

  const removeSaved = async (id: string) => {
    try {
      await api.questions.remove(id)
      setSaved((list) => list.filter((q) => q.id !== id))
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const turns = useMemo(() => turnContext(events), [events])
  const savedSet = useMemo(() => new Set(saved.map((q) => q.question)), [saved])

  useEffect(() => {
    if (!current) return
    const sub = followSession(current, (e) =>
      setStream((s) =>
        s.sid === current
          ? { sid: current, events: [...s.events, e] }
          : { sid: current, events: [e] },
      ),
    )
    return () => sub.close()
  }, [current])

  const busy = useMemo(() => {
    const lastUser = events.findLastIndex(
      (e) => e.type === 'user_message' || e.type === 'plan_confirmed',
    )
    const lastDone = events.findLastIndex((e) => e.type === 'turn_done')
    return lastUser > lastDone
  }, [events])

  const plans = useMemo(() => {
    const nodes: Record<string, TaskNode[]> = {}
    const confirmed = new Set<string>()
    for (const e of events) {
      const id = e.payload.planId as string | undefined
      if (!id) continue
      if (e.type === 'plan_confirmed') confirmed.add(id)
      if (Array.isArray(e.payload.nodes)) nodes[id] = e.payload.nodes as TaskNode[]
    }
    // Node progress events carry only the node id; fold them into the latest plan.
    for (const e of events) {
      if (!['node_started', 'node_done', 'node_failed'].includes(e.type)) continue
      for (const list of Object.values(nodes)) {
        const i = list.findIndex((n) => n.id === e.payload.node)
        const node = list[i]
        if (!node) continue
        list[i] = {
          ...node,
          status:
            e.type === 'node_started' ? 'RUNNING' : e.type === 'node_done' ? 'DONE' : 'FAILED',
          summary: (e.payload.summary as string | undefined) ?? node.summary,
        }
      }
    }
    return { nodes, confirmed }
  }, [events])

  const send = useCallback(
    async (message: string, opts: AskOptions = {}) => {
      const value = message.trim()
      if (!value) return
      setError(null)
      try {
        let sid = current
        if (!sid) {
          const s = await api.newSession(value.slice(0, 40))
          setSessions((list) => [s, ...list])
          setCurrent(s.id)
          sid = s.id
        }
        await api.send(sid, value, opts)
        setText('')
      } catch (e) {
        setError((e as Error).message)
      }
    },
    [current],
  )

  // Ask once, even when effects run twice in development.
  const asked = useRef(false)
  useEffect(() => {
    if (!autoAsk || !initialText.trim() || asked.current) return
    asked.current = true
    void Promise.resolve().then(() => send(initialText))
  }, [autoAsk, initialText, send])

  return (
    <div className="chat">
      <nav className="sessions" aria-label="会话列表">
        <button type="button" onClick={() => setCurrent(null)}>
          新对话
        </button>
        <ul>
          {sessions.map((s) => (
            <li key={s.id}>
              <button
                type="button"
                aria-current={s.id === current ? 'true' : undefined}
                onClick={() => setCurrent(s.id)}
              >
                {s.title}
              </button>
            </li>
          ))}
        </ul>
      </nav>
      <main className="conversation">
        <div className="events" aria-live="polite">
          {!current && (
            <div className="welcome">
              <h2>想了解什么数据？</h2>
              {saved.length > 0 ? (
                <div role="group" aria-label="我的常用问题">
                  <h3>我的常用问题</h3>
                  {saved.slice(0, 8).map((q) => (
                    <button type="button" key={q.id} onClick={() => void send(q.question)}>
                      {q.question}
                    </button>
                  ))}
                </div>
              ) : (
                SUGGESTIONS.map((s) => (
                  <button type="button" key={s} onClick={() => void send(s)}>
                    {s}
                  </button>
                ))
              )}
            </div>
          )}
          {events.map((e) => (
            <EventCard
              key={e.seq}
              event={e}
              planNodes={plans.nodes}
              planConfirmed={plans.confirmed}
              turn={turns.get(e.seq)}
              onAsk={(t, opts) => void send(t, opts)}
              onSaved={loadSaved}
              savedQuestions={savedSet}
              canBuildDashboards={canBuildDashboards}
              onOpenDashboard={onOpenDashboard}
              onOpenAnalysis={onOpenAnalysis}
            />
          ))}
          {busy && (
            <p className="thinking" role="status">
              正在分析…
            </p>
          )}
        </div>
        {current && saved.length > 0 && (
          <div className="saved-row" role="group" aria-label="常用问题">
            <span>常用：</span>
            {saved.slice(0, 5).map((q) => (
              <button type="button" key={q.id} onClick={() => void send(q.question)}>
                {q.question}
              </button>
            ))}
            <button
              type="button"
              className="link"
              aria-expanded={managing}
              onClick={() => setManaging((m) => !m)}
            >
              管理
            </button>
          </div>
        )}
        {managing && saved.length > 0 && (
          <ul className="saved-list" aria-label="管理常用问题">
            {saved.map((q) => (
              <li key={q.id}>
                {q.question}
                <button
                  type="button"
                  className="link"
                  aria-label={`删除常用问题「${q.question}」`}
                  onClick={() => void removeSaved(q.id)}
                >
                  删除
                </button>
              </li>
            ))}
          </ul>
        )}
        <form
          className="composer"
          onSubmit={(e) => {
            e.preventDefault()
            void send(text)
          }}
        >
          <label htmlFor="question" className="visually-hidden">
            问题
          </label>
          <input
            id="question"
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="用自然语言提问，例如：上周各大区GMV"
            maxLength={2000}
          />
          <button type="submit" disabled={!text.trim()}>
            发送
          </button>
        </form>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
      </main>
    </div>
  )
}
