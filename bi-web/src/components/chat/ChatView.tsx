import { Alert, Button } from '@heroui/react'
import { ArrowDown, Bookmark, Sparkles, Trash2 } from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { api, followSession } from '../../lib/api'
import type { AskOptions, SavedQuestion } from '../../lib/conversation'
import type { SemanticQuery } from '../../lib/dashboard'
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
      <main className="conversation new-task flex min-h-full flex-col items-center justify-center px-5 py-10">
        <div className="hero flex w-full max-w-[760px] flex-col gap-6">
          <div className="flex flex-col items-center text-center">
            <span className="mb-3 inline-flex items-center gap-1.5 rounded-full border border-accent/20 bg-accent-soft px-3 py-1 text-xs font-medium text-accent-soft-foreground">
              <Sparkles className="h-3.5 w-3.5" aria-hidden="true" />
              <span>智能问数工作台</span>
            </span>
            <h2 className="m-0 text-2xl font-semibold tracking-tight text-foreground sm:text-3xl">
              {greeting(userName)}
              <span className="mt-1.5 block text-base font-normal text-muted">
                今天想要分析什么？
              </span>
            </h2>
          </div>

          {composer(true)}

          <div
            className="shortcuts flex flex-wrap justify-center gap-2"
            role="group"
            aria-label="快捷入口"
          >
            {SHORTCUTS.map((s) => (
              <button
                type="button"
                key={s.label}
                onClick={() => {
                  setText(s.text)
                  requestAnimationFrame(() => box.current?.focus())
                }}
                className="cursor-pointer rounded-full border border-border bg-surface px-3.5 py-1.5 text-xs font-medium text-foreground shadow-2xs transition-all duration-150 hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
              >
                {s.label}
              </button>
            ))}
          </div>

          {saved.length > 0 && (
            <div
              className="saved rounded-2xl border border-border bg-surface/80 p-4 shadow-2xs"
              role="group"
              aria-label="我的常用问题"
            >
              <div className="mb-3 flex items-center justify-between gap-2">
                <h3 className="m-0 flex items-center gap-1.5 text-xs font-semibold tracking-wide text-muted uppercase">
                  <Bookmark className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
                  <span>我的常用问题</span>
                </h3>
                <button
                  type="button"
                  className="link cursor-pointer border-0 bg-transparent px-1.5 py-0.5 text-xs font-medium text-accent hover:underline"
                  aria-expanded={managing}
                  onClick={() => setManaging((m) => !m)}
                >
                  {managing ? '完成' : '管理'}
                </button>
              </div>
              <ul className="m-0 flex list-none flex-wrap gap-2 p-0">
                {saved.slice(0, managing ? saved.length : 6).map((q) => (
                  <li key={q.id} className="inline-flex items-center gap-1">
                    <button
                      type="button"
                      onClick={() => void send(q.question)}
                      className="cursor-pointer rounded-xl border border-border bg-surface-secondary/70 px-3 py-1.5 text-left text-xs text-foreground transition-colors hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground"
                    >
                      {q.question}
                    </button>
                    {managing && (
                      <button
                        type="button"
                        className="link inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-danger hover:bg-danger-soft"
                        aria-label={`删除常用问题「${q.question}」`}
                        onClick={() => void removeSaved(q.id)}
                      >
                        <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                      </button>
                    )}
                  </li>
                ))}
              </ul>
            </div>
          )}

          {error && (
            <Alert status="danger" className="error" role="alert">
              <Alert.Content>
                <Alert.Description>{error}</Alert.Description>
              </Alert.Content>
            </Alert>
          )}
        </div>
      </main>
    )
  }

  return (
    <main className="conversation relative flex h-full min-h-0 flex-col bg-surface">
      <header className="conversation-head flex h-12 shrink-0 items-center justify-between gap-3 border-b border-separator/80 bg-surface/90 px-6 backdrop-blur-md">
        <h2 className="m-0 truncate text-sm font-semibold tracking-tight text-foreground">
          {session.title}
        </h2>
        <SessionMenu session={session} onChanged={onChanged} onDeleted={onDeleted} />
      </header>

      <div
        className="turns min-h-0 flex-1 overflow-y-auto px-5 pt-6 pb-8"
        ref={scroller}
        onScroll={(e) => {
          const el = e.currentTarget
          setAtBottom(el.scrollHeight - el.scrollTop - el.clientHeight < BOTTOM_SLACK)
        }}
      >
        <div className="column mx-auto flex w-full max-w-[820px] flex-col gap-8" aria-live="polite">
          {turns.map((t, i) => (
            <div className="turn flex flex-col gap-5" key={t.user?.seq ?? `t${i}`}>
              <UserMessage turn={t} />
              <AssistantTurn turn={t} ctx={ctx} />
            </div>
          ))}
        </div>
      </div>

      {!atBottom && (
        <Button
          type="button"
          variant="secondary"
          size="sm"
          isIconOnly
          className="to-bottom absolute bottom-36 left-1/2 z-10 -translate-x-1/2 rounded-full border border-border bg-surface shadow-md"
          aria-label="回到最新"
          onPress={() => {
            const el = scroller.current
            if (el) el.scrollTop = el.scrollHeight
            setAtBottom(true)
          }}
        >
          <ArrowDown className="h-4 w-4" aria-hidden="true" />
        </Button>
      )}

      <div className="column dock relative mx-auto w-full max-w-[860px] shrink-0 bg-gradient-to-t from-surface via-surface/96 to-transparent px-5 pt-3 pb-4">
        {composer(false)}
        {error && (
          <p className="error mt-2 mb-0" role="alert">
            {error}
          </p>
        )}
      </div>
    </main>
  )
}
