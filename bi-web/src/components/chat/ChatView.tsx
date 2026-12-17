import type { SemanticQuery } from '../../lib/dashboard'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { api, followSession } from '../../lib/api'
import type { AskOptions, SavedQuestion } from '../../lib/conversation'
import type { SessionEvent, SessionInfo } from '../../lib/types'
import {
  confirmedPlans,
  dataChoices,
  greeting,
  groupTurns,
  lastPinned,
  planNodes,
  SHORTCUTS,
  type DataChoice,
  type PinnedDataset,
} from '../../lib/workspace'
import { SessionMenu } from '../workspace/SessionMenu'
import { AssistantTurn, UserMessage, type TurnContext } from './AssistantTurn'
import { Composer } from './Composer'

/** How close to the end (px) still counts as being at the bottom. */
const BOTTOM_SLACK = 80

/**
 * A conversation with the assistant: a new task (greeting and a big question box) or an open
 * session, its turns streamed and resumed over SSE, the box below.
 */
export function ChatView({
  session,
  userName,
  initialText = '',
  autoAsk = false,
  initialPinned = [],
  canBuildDashboards = false,
  onCreated,
  onChanged,
  onDeleted,
  onOpenDashboard,
  onOpenAnalysis,
}: {
  /** The open conversation, or null for a new task. */
  session: SessionInfo | null
  userName: string
  initialText?: string
  /** Ask initialText right away instead of only filling the box (e.g. 分析原因 from an alert). */
  autoAsk?: boolean
  /** Data a new task starts limited to (e.g. 去提问 in 我的数据). */
  initialPinned?: PinnedDataset[]
  /** Show 加入看板 on answers (analysts, data stewards, admins). */
  canBuildDashboards?: boolean
  onCreated: (s: SessionInfo) => void
  onChanged: (s: SessionInfo) => void
  onDeleted: (id: string) => void
  onOpenDashboard?: (id: string) => void
  /** Opens an answer's query in 分析. */
  onOpenAnalysis?: (query: SemanticQuery) => void
}) {
  const current = session?.id ?? null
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
  const [choices, setChoices] = useState<DataChoice[]>([])
  // Data the user picked in this view; otherwise the session's latest message decides.
  const [picked, setPicked] = useState<{ sid: string | null; list: PinnedDataset[] } | null>(
    initialPinned.length > 0 ? { sid: null, list: initialPinned } : null,
  )
  const pinned = picked && picked.sid === current ? picked.list : lastPinned(events)
  const box = useRef<HTMLTextAreaElement | null>(null)
  const scroller = useRef<HTMLDivElement | null>(null)
  const [atBottom, setAtBottom] = useState(true)

  useEffect(() => {
    api.analysis.fields().then(
      (f) => setChoices(dataChoices(f.datasets, f.metrics)),
      () => setChoices([]),
    )
  }, [])

  const loadSaved = useCallback(() => {
    api.questions.saved().then(setSaved, () => setSaved([]))
  }, [])
  useEffect(loadSaved, [loadSaved])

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

  // Follow new content while the reader is at the end.
  useEffect(() => {
    const el = scroller.current
    if (el && atBottom) el.scrollTop = el.scrollHeight
  }, [events, atBottom])

  const turns = useMemo(() => groupTurns(events), [events])
  const busy = turns.at(-1)?.status === 'running'
  const datasetNames = useMemo(() => new Map(choices.map((c) => [c.key, c.name])), [choices])
  const savedSet = useMemo(() => new Set(saved.map((q) => q.question)), [saved])

  const send = useCallback(
    async (message: string, opts: AskOptions = {}) => {
      const value = message.trim()
      if (!value) return
      setError(null)
      // An explicit empty list (取消限定后重问) clears the limit.
      const limit = opts.datasets ?? pinned.map((d) => d.key)
      try {
        let sid = current
        if (!sid) {
          const s = await api.newSession(value.slice(0, 40))
          onCreated(s)
          sid = s.id
        }
        if (opts.datasets) setPicked({ sid, list: [] })
        else if (picked && picked.sid === current) setPicked({ sid, list: picked.list })
        await api.send(sid, value, { ...opts, datasets: limit })
        setText('')
        setAtBottom(true)
      } catch (e) {
        setError((e as Error).message)
      }
    },
    [current, onCreated, picked, pinned],
  )

  // Ask once, even when effects run twice in development.
  const asked = useRef(false)
  useEffect(() => {
    if (!autoAsk || !initialText.trim() || asked.current) return
    asked.current = true
    void Promise.resolve().then(() => send(initialText))
  }, [autoAsk, initialText, send])

  const removeSaved = async (id: string) => {
    try {
      await api.questions.remove(id)
      setSaved((list) => list.filter((q) => q.id !== id))
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const ctx: TurnContext = {
    planNodes: planNodes(events),
    planConfirmed: confirmedPlans(events),
    datasetNames,
    onAsk: (t, opts) => void send(t, opts),
    onSaved: loadSaved,
    savedQuestions: savedSet,
    canBuildDashboards,
    onOpenDashboard,
    onOpenAnalysis,
  }

  const composer = (large: boolean) => (
    <Composer
      large={large}
      value={text}
      onChange={setText}
      onSend={() => void send(text)}
      busy={busy}
      pinned={pinned}
      onPinnedChange={(list) => setPicked({ sid: current, list })}
      choices={choices}
      placeholder={large ? '给智析助手一个分析任务，输入 @ 选择数据' : '继续追问，输入 @ 选择数据'}
      inputRef={box}
    />
  )

  if (!session) {
    return (
      <main className="conversation new-task">
        <div className="hero">
          <h2>
            {greeting(userName)}
            <span>今天想要分析什么？</span>
          </h2>
          {composer(true)}
          <div className="shortcuts" role="group" aria-label="快捷入口">
            {SHORTCUTS.map((s) => (
              <button
                type="button"
                key={s.label}
                onClick={() => {
                  setText(s.text)
                  requestAnimationFrame(() => box.current?.focus())
                }}
              >
                {s.label}
              </button>
            ))}
          </div>
          {saved.length > 0 && (
            <div className="saved" role="group" aria-label="我的常用问题">
              <h3>
                我的常用问题
                <button
                  type="button"
                  className="link"
                  aria-expanded={managing}
                  onClick={() => setManaging((m) => !m)}
                >
                  {managing ? '完成' : '管理'}
                </button>
              </h3>
              <ul>
                {saved.slice(0, managing ? saved.length : 6).map((q) => (
                  <li key={q.id}>
                    <button type="button" onClick={() => void send(q.question)}>
                      {q.question}
                    </button>
                    {managing && (
                      <button
                        type="button"
                        className="link"
                        aria-label={`删除常用问题「${q.question}」`}
                        onClick={() => void removeSaved(q.id)}
                      >
                        删除
                      </button>
                    )}
                  </li>
                ))}
              </ul>
            </div>
          )}
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
        </div>
      </main>
    )
  }

  return (
    <main className="conversation">
      <header className="conversation-head">
        <h2>{session.title}</h2>
        <SessionMenu session={session} onChanged={onChanged} onDeleted={onDeleted} />
      </header>
      <div
        className="turns"
        ref={scroller}
        onScroll={(e) => {
          const el = e.currentTarget
          setAtBottom(el.scrollHeight - el.scrollTop - el.clientHeight < BOTTOM_SLACK)
        }}
      >
        <div className="column" aria-live="polite">
          {turns.map((t, i) => (
            <div className="turn" key={t.user?.seq ?? `t${i}`}>
              <UserMessage turn={t} />
              <AssistantTurn turn={t} ctx={ctx} />
            </div>
          ))}
        </div>
      </div>
      {!atBottom && (
        <button
          type="button"
          className="to-bottom"
          aria-label="回到最新"
          onClick={() => {
            const el = scroller.current
            if (el) el.scrollTop = el.scrollHeight
            setAtBottom(true)
          }}
        >
          ↓
        </button>
      )}
      <div className="column dock">
        {composer(false)}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
      </div>
    </main>
  )
}
