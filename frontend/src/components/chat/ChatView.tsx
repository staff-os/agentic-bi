import {
  isQuestionFile,
  fileShortcuts,
  draftFields,
  filePrompt,
  type QuestionFile,
} from '../../lib/questionFiles'
import { useFileAttachment } from './useFileAttachment'
import { useQuestionFile } from './useQuestionFile'
import { DeleteDialog } from '../ui'
import type { BusinessAction, BusinessCatalog } from '../../lib/business'
import { Alert, Button } from '@heroui/react'
import { ArrowDown, Bookmark, Database, PanelRight, Sparkles, Trash2 } from 'lucide-react'
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useNarrow } from '../../lib/useNarrow'
import { DeliveryTracker } from '../../lib/diagnostics'
import { DeliveryMarker, operationOf } from './DeliveryMarker'
import { OperationButton } from './Diagnostics'
import { ApiError, api, followSession } from '../../lib/api'
import type { AskOptions, SavedQuestion } from '../../lib/conversation'
import type { SemanticQuery } from '../../lib/dashboard'
import type { SessionEvent, SessionInfo } from '../../lib/types'
import {
  activeBusinessCard,
  confirmedPlans,
  dataChoices,
  greeting,
  groupTurns,
  lastPinned,
  messageDatasets,
  MAX_PINNED,
  unavailablePinned,
  pin,
  planNodes,
  questionShortcuts,
  type DataChoice,
  type PinnedDataset,
} from '../../lib/workspace'
import { ErrorBoundary } from '../ErrorBoundary'
import { SessionMenu } from '../workspace/SessionMenu'
import { AssistantTurn, UserMessage, type TurnContext } from './AssistantTurn'
import { useModelOptions } from './useModelOptions'
import { Composer } from './Composer'
import {
  extractArtifact,
  ResearchArtifactPane,
  type ArtifactSnapshot,
} from './ResearchArtifactPane'

/** How close to the end (px) still counts as being at the bottom. */
const BOTTOM_SLACK = 80

interface Submission {
  text?: string
  id?: string
  timer?: number
  received: Set<string>
}

/**
 * A conversation with the assistant: a new task (greeting and a big question box) or an open
 * session rendered in the Monochrome Graphite two-column Research Artifact layout.
 */
const QuestionFileDialog = lazy(() => import('./QuestionFileDialog'))
const RecentFiles = lazy(() =>
  import('./QuestionFileDialog').then((m) => ({ default: m.RecentFiles })),
)
const BusinessDialog = lazy(() => import('./BusinessDialog'))

export function ChatView({
  session,
  userName,
  initialText = '',
  autoAsk = false,
  initialPinned = [],
  canBuildDashboards = false,
  canCreateAlerts = false,
  onCreated,
  onChanged,
  onDeleted,
  onOpenDashboard,
  onOpenAnalysis,
  onOpenAlert,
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
  /** Show 设为告警 on answers about one metric. */
  canCreateAlerts?: boolean
  onCreated: (s: SessionInfo) => void
  onChanged: (s: SessionInfo) => void
  onDeleted: (id: string) => void
  onOpenDashboard?: (id: string) => void
  /** Opens an answer's query in 分析. */
  onOpenAnalysis?: (query: SemanticQuery) => void
  /** Shows a saved alert in 我的订阅. */
  onOpenAlert?: (id: string) => void
}) {
  const current = session?.id ?? null
  // Events are kept with the session they belong to, so switching sessions shows nothing stale.
  const [stream, setStream] = useState<{ sid: string | null; events: SessionEvent[] }>({
    sid: null,
    events: [],
  })
  const events = useMemo(() => (stream.sid === current ? stream.events : []), [stream, current])
  const [selection, setSelection] = useState<{ sid: string | null; id: string } | null>(null)
  const lastModel = events.findLast(
    (e) => e.type === 'user_message' && !messageDatasets(e).some((d) => isQuestionFile(d.key)),
  )?.payload.modelId
  const modelId =
    selection?.sid === current ? selection.id : typeof lastModel === 'string' ? lastModel : ''
  const [text, setText] = useState(initialText)
  const [error, setError] = useState<string | null>(null)
  const [removing, setRemoving] = useState<SavedQuestion | null>(null)
  const [businessChat, setBusinessChat] = useState(false)
  // 试点设置只控制菜单。收到服务端可操作的卡片时，作废更早发出的菜单请求。
  const menuVersion = useRef(0)
  useEffect(() => {
    let mounted = true
    function refresh() {
      const version = ++menuVersion.current
      api.business.settings().then(
        (settings) => {
          if (mounted && menuVersion.current === version)
            setBusinessChat(settings.businessChatMode === 'ACTIVE')
        },
        () => {
          // 读取失败时保留上一次确认的菜单状态。
        },
      )
    }
    refresh()
    window.addEventListener('focus', refresh)
    return () => {
      mounted = false
      window.removeEventListener('focus', refresh)
    }
  }, [])
  const [saved, setSaved] = useState<SavedQuestion[]>([])
  const [managing, setManaging] = useState(false)
  const [choices, setChoices] = useState<DataChoice[] | null>(null)
  // Data the user picked in this view; otherwise the session's latest message decides.
  const [picked, setPicked] = useState<{ sid: string | null; list: PinnedDataset[] } | null>(
    initialPinned.length > 0 ? { sid: null, list: initialPinned } : null,
  )
  const previous = lastPinned(events)
  const pinned = picked && picked.sid === current ? picked.list : previous
  const filePin = pinned.find((d) => isQuestionFile(d.key))
  const { models, refresh: loadModels, onRejected } = useModelOptions(!filePin)
  const previousFileKey = previous.find((d) => isQuestionFile(d.key))?.key
  const { file, notice: fileNotice, setLoaded } = useQuestionFile(filePin?.key)
  const box = useRef<HTMLTextAreaElement | null>(null)
  const scroller = useRef<HTMLDivElement | null>(null)
  const [atBottom, setAtBottom] = useState(true)
  // Research artifact panel toggle & selected turn index (resets cleanly per session).
  const compact = useNarrow(1120)
  const reportButton = useRef<HTMLButtonElement>(null)
  const closeReport = useRef<HTMLButtonElement>(null)
  const [artifactPref, setArtifactPref] = useState<{ sid: string | null; open: boolean }>({
    sid: null,
    open: true,
  })
  const [focusedTurnPref, setFocusedTurnPref] = useState<{
    sid: string | null
    index: number | null
  }>({ sid: null, index: null })

  useEffect(() => {
    api.analysis.fields().then(
      (f) => setChoices(dataChoices(f.datasets, f.metrics)),
      () => setChoices(null),
    )
  }, [])

  const loadSaved = useCallback(() => {
    api.questions.saved().then(setSaved, () => setSaved([]))
  }, [])
  useEffect(loadSaved, [loadSaved])

  const [delivery] = useState(() => new DeliveryTracker())
  const [submission, setSubmission] = useState<{ sid: string; id: string }>()
  const [sending, setSending] = useState(false)
  const [delayed, setDelayed] = useState(false)
  const [limitedSession, setLimitedSession] = useState<string | null>(null)
  const waitingForStream = !!current && limitedSession === current
  const pending = useRef<Submission | null>(null)
  const [acceptedCard, setAcceptedCard] = useState<number>()
  const active = useRef(true)
  useEffect(() => {
    active.current = true
    return () => {
      active.current = false
      window.clearTimeout(pending.current?.timer)
    }
  }, [])

  useEffect(() => {
    if (!current) return
    const sub = followSession(
      current,
      (e) => {
        delivery.received(e)
        if (
          (e.type === 'business_clarification' || e.type === 'business_preview') &&
          e.payload.actionable === true
        ) {
          menuVersion.current++
          setBusinessChat(true)
        }
        if (e.type === 'user_message') setDelayed(false)
        // 接口返回 202 时任务可能还在排队，等提问事件接手执行状态。
        const request = pending.current
        if (e.type === 'user_message' && request) {
          // 按钮动作的消息由服务端生成，先到的事件也要等操作编号匹配。
          if (e.operationId) request.received.add(e.operationId)
          if (
            request.id
              ? e.operationId === request.id
              : request.text && request.text === e.payload.text
          ) {
            window.clearTimeout(request.timer)
            pending.current = null
            setSending(false)
          }
        }
        setStream((s) =>
          s.sid === current
            ? { sid: current, events: [...s.events, e] }
            : { sid: current, events: [e] },
        )
      },
      () => delivery.disconnected(),
      (waiting) => setLimitedSession(waiting ? current : null),
    )
    return () => sub.close()
  }, [current, delivery])

  // Follow new content while the reader is at the end.
  useEffect(() => {
    const el = scroller.current
    if (el && atBottom) el.scrollTop = el.scrollHeight
  }, [events, atBottom])

  const turns = useMemo(() => groupTurns(events), [events])
  const allPlanNodes = useMemo(() => planNodes(events), [events])
  const allConfirmedPlans = useMemo(() => confirmedPlans(events), [events])
  const focusBox = () => requestAnimationFrame(() => box.current?.focus())
  function selectFile(next: QuestionFile, edit?: { group?: string }) {
    if (!active.current) return
    if (file && edit) {
      const { group } = edit
      setText((draft) => {
        const before = draftFields(file, draft)
        if (
          before.custom ||
          (group === undefined && (!before.metric || next.metrics.includes(before.metric)))
        )
          return draft
        const metric = next.metrics.includes(before.metric)
          ? before.metric
          : (next.metrics[0] ?? '记录数')
        const by = group ?? before.group
        return filePrompt(metric, next.dimensions.includes(by) ? by : '')
      })
    }
    setLoaded(next)
    setPicked({ sid: current, list: [{ key: next.key, name: next.name }] })
    setError(null)
  }
  const attachment = useFileAttachment(file, selectFile, focusBox)
  const editingFile = typeof attachment.mode === 'object' ? attachment.mode : undefined
  const panelOpen = editingFile?.kind === 'panel'
  const busy =
    waitingForStream ||
    sending ||
    turns.at(-1)?.status === 'running' ||
    !!attachment.status ||
    !!attachment.mode
  const unavailable = filePin ? (file ? undefined : filePin) : unavailablePinned(pinned, choices)
  const datasetNames = useMemo(() => {
    const names = new Map((choices ?? []).map((c) => [c.key, c.name]))
    for (const turn of turns)
      for (const dataset of messageDatasets(turn.user)) {
        if (isQuestionFile(dataset.key)) names.set(dataset.key, dataset.name)
      }
    return names
  }, [choices, turns])
  const savedSet = useMemo(() => new Set(saved.map((q) => q.question)), [saved])

  const artifactsByTurn = useMemo(() => {
    const map = new Map<number, ArtifactSnapshot>()
    turns.forEach((turn, idx) => {
      const snap = extractArtifact(turn, idx, allPlanNodes)
      if (!snap) return
      // 研报标题保留最初的业务问题，避免只显示最后一步的「确认取数」。
      if (snap.answerEvent?.payload.source === 'ontology' && turn.user?.payload.parentCardSeq) {
        const card = events.find((e) => e.seq === turn.user?.payload.parentCardSeq)
        const original = events.find(
          (e) => e.seq === card?.payload.originSeq && e.type === 'user_message',
        )
        if (typeof original?.payload.text === 'string') snap.question = original.payload.text
      }
      map.set(idx, snap)
    })
    return map
  }, [turns, allPlanNodes, events])

  const latestArtifactIndex = useMemo(() => {
    let last: number | null = null
    for (const idx of artifactsByTurn.keys()) last = idx
    return last
  }, [artifactsByTurn])

  const selectedArtifactIndex =
    focusedTurnPref.sid === current &&
    focusedTurnPref.index !== null &&
    artifactsByTurn.has(focusedTurnPref.index)
      ? focusedTurnPref.index
      : latestArtifactIndex

  const activeArtifact =
    selectedArtifactIndex !== null ? (artifactsByTurn.get(selectedArtifactIndex) ?? null) : null
  const artifactVisible =
    !panelOpen &&
    activeArtifact !== null &&
    (artifactPref.sid === current ? artifactPref.open : !compact)

  const activeCard = filePin ? undefined : activeBusinessCard(turns.at(-1), pinned)
  const send = useCallback(
    async (
      message: string | { cardSeq: number; choice: BusinessAction },
      opts: AskOptions = {},
      fromComposer = false,
    ) => {
      if (busy || pending.current || !active.current) return
      const value = typeof message === 'string' ? message.trim() : undefined
      if (
        typeof message === 'string'
          ? !value
          : !current || message.cardSeq !== activeCard || message.cardSeq === acceptedCard
      )
        return
      setError(null)
      // An explicit empty list (取消限定后重问) clears the limit.
      const limit = opts.datasets ?? pinned.map((d) => d.key)
      if (unavailable && limit.includes(unavailable.key)) {
        setError(fileNotice ?? '请先移除没有可用指标的限定数据，再选择其他数据集')
        return
      }
      setDelayed(false)
      const finish = delivery.start()
      setSubmission(undefined)
      const request: Submission = { text: value, received: new Set() }
      pending.current = request
      setSending(true)
      let sid = current
      const selectedFile = limit.find(isQuestionFile)
      try {
        if (!sid) {
          if (!value) throw new Error('请在当前对话中重新核对条件。')
          const s = await api.newSession(value.slice(0, 40))
          if (!active.current) return
          onCreated(s)
          sid = s.id
        }
        if (opts.datasets) setPicked({ sid, list: [] })
        else if (picked && picked.sid === current) setPicked({ sid, list: picked.list })
        setSelection({ sid, id: modelId })
        const accepted =
          typeof message !== 'string'
            ? await api.business.act(sid, message.cardSeq, message.choice, limit)
            : await api.send(sid, message.trim(), {
                ...opts,
                datasets: limit,
                modelId: selectedFile ? 'rules' : modelId,
                fresh: selectedFile !== previousFileKey ? true : opts.fresh,
              })
        if (!active.current) return
        finish(accepted.operationId)
        if (accepted.operationId) setSubmission({ sid, id: accepted.operationId })
        if (typeof message !== 'string') setAcceptedCard(message.cardSeq)
        request.id = accepted.operationId
        if (pending.current === request && request.id && request.received.has(request.id)) {
          pending.current = null
          setSending(false)
        }
        if (pending.current === request) {
          pending.current.timer = window.setTimeout(() => {
            if (pending.current !== request) return
            pending.current = null
            setSending(false)
            setDelayed(true)
          }, 30000)
        }
        if (fromComposer) setText((draft) => (draft === message ? '' : draft))
        setAtBottom(true)
        setFocusedTurnPref({ sid, index: null })
      } catch (e) {
        finish()
        if (pending.current !== request) return
        if (e instanceof ApiError && e.operationId && sid) setSubmission({ sid, id: e.operationId })
        pending.current = null
        setSending(false)
        if (active.current && !selectedFile && typeof message === 'string') onRejected(e, modelId)
        setError((e as Error).message)
      }
    },
    [
      busy,
      activeCard,
      acceptedCard,
      current,
      onCreated,
      picked,
      pinned,
      unavailable,
      fileNotice,
      previousFileKey,
      modelId,
      onRejected,
      delivery,
    ],
  )

  // Ask once, even when effects run twice in development.
  const asked = useRef(false)
  useEffect(() => {
    if (!autoAsk || !initialText.trim() || asked.current) return
    asked.current = true
    void Promise.resolve().then(() => send(initialText, {}, true))
  }, [autoAsk, initialText, send])

  const removeSaved = async (id: string) => {
    try {
      await api.questions.remove(id)
      setSaved((list) => list.filter((q) => q.id !== id))
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const baseCtx: TurnContext = {
    busy,
    business: {
      activeSeq: activeCard === acceptedCard ? undefined : activeCard,
      blocked: busy || !!unavailable,
      original: (seq) => {
        const original = events.find((e) => e.seq === seq && e.type === 'user_message')?.payload
          .text
        return typeof original === 'string' ? original : undefined
      },
      submit: (cardSeq, choice) => void send({ cardSeq, choice }),
    },
    pinnedKeys: pinned.map((d) => d.key),
    pinLimitReached: !unavailable && pinned.length >= MAX_PINNED,
    onUnpin: (key) => {
      setPicked({ sid: current, list: pinned.filter((d) => d.key !== key) })
      box.current?.focus()
    },
    onPin: (key) => {
      const choice = choices?.find((item) => item.key === key && item.metrics.length > 0)
      if (!choice) {
        setError('该数据集当前不可用，请刷新目录后重试。')
        return
      }
      const next = pin(
        pinned.filter((d) => d.key !== unavailable?.key),
        { key, name: choice.name },
      )
      setError(next.refused)
      if (!next.refused) {
        setPicked({ sid: current, list: next.list })
        box.current?.focus()
      }
    },
    planNodes: allPlanNodes,
    planActions: {
      busy,
      startDelivery: () => delivery.start(),
      onRestart: () => {
        setAtBottom(true)
        setFocusedTurnPref({ sid: current, index: null })
      },
    },
    planConfirmed: allConfirmedPlans,
    datasetNames,
    onAsk: (t, opts) => void send(t, opts),
    onRevise: (question) => {
      if (busy) return
      if (text && text !== question) {
        setError('输入框里还有草稿，已保留原内容。清空草稿后可重新编辑该问题。')
      } else {
        setError(null)
        setText(question)
      }
      box.current?.focus()
    },
    onSaved: loadSaved,
    savedQuestions: savedSet,
    canBuildDashboards,
    onOpenDashboard,
    onOpenAnalysis,
    alertsAs: canCreateAlerts ? userName : undefined,
    onOpenAlert,
  }

  const [business, setBusiness] = useState<{
    session: string
    catalog: BusinessCatalog
    datasets: string[]
  } | null>(null)
  const openingBusiness = useRef(false)
  async function openBusiness() {
    if (busy || openingBusiness.current || !active.current) return
    openingBusiness.current = true
    setSending(true)
    setError(null)
    try {
      const datasets = pinned.map((p) => p.key)
      const catalog = await api.business.catalog(datasets)
      if (!catalog.objects.length) {
        setError('当前范围还没有可用的业务对象，请先在「数据集」中发布定义。')
        return
      }
      let sid = current
      if (!sid) {
        const created = await api.newSession('业务对象查询')
        if (!active.current) return
        sid = created.id
        setPicked({ sid, list: pinned })
        onCreated(created)
      }
      if (active.current) setBusiness({ session: sid, catalog, datasets })
    } catch (e) {
      setError(e instanceof Error ? e.message : '加载业务对象失败')
    } finally {
      openingBusiness.current = false
      setSending(false)
    }
  }

  const fileFields = file && draftFields(file, text)
  const fileEditor = editingFile && (
    <Suspense fallback={<p role="status">正在打开字段设置…</p>}>
      <QuestionFileDialog
        editor={editingFile}
        compact={compact}
        status={attachment.status}
        error={attachment.error}
        onSave={attachment.save}
        onClose={attachment.close}
        clearError={attachment.clearError}
        draftGroup={fileFields?.group ?? ''}
        customDraft={fileFields?.custom ?? false}
        available={editingFile.kind !== 'panel' || editingFile.file.key === file?.key}
      />
    </Suspense>
  )
  const composer = (large: boolean) => (
    <>
      {attachment.mode === 'recent' && (
        <Suspense fallback={<p role="status">正在打开最近上传…</p>}>
          <RecentFiles {...attachment} />
        </Suspense>
      )}
      {attachment.mode === 'delete' && filePin && (
        <DeleteDialog
          title="删除文件"
          name={filePin.name}
          onClose={attachment.close}
          onConfirm={async () => {
            await api.questionFiles.remove(filePin.key)
            setLoaded(undefined)
            setPicked({ sid: current, list: [] })
            setError(null)
            requestAnimationFrame(() => box.current?.focus())
          }}
        >
          删除后无法再用此配置提问。已生成的历史回答和其他配置会保留。
        </DeleteDialog>
      )}
      <Composer
        attachment={attachment}
        file={file}
        fileNotice={fileNotice}
        models={models}
        modelId={modelId}
        onModelChange={(id) => {
          setSelection({ sid: current, id })
          setError(null)
        }}
        onRefreshModels={loadModels}
        onBusiness={() => void openBusiness()}
        businessChat={businessChat}
        large={large}
        value={text}
        onChange={setText}
        onSend={() => void send(text, {}, true)}
        busy={busy}
        sending={sending}
        pinned={pinned}
        onPinnedChange={(list) => {
          setPicked({ sid: current, list })
          attachment.clearError()
          setError(null)
        }}
        choices={choices ?? []}
        unavailable={unavailable}
        placeholder={
          file
            ? '例如，' + (fileShortcuts(file).at(-1)?.text ?? '记录数是多少？')
            : large
              ? '给智析助手一个分析任务，输入 @ 选择数据'
              : '继续追问，输入 @ 选择数据'
        }
        inputRef={box}
      />
    </>
  )

  // Opening and closing swap one button for another; focus follows to the one that undoes it.
  const showArtifact = (open: boolean) => {
    setArtifactPref({ sid: current, open })
    requestAnimationFrame(() => (open ? closeReport : reportButton).current?.focus())
  }

  if (!session) {
    return (
      <div className={panelOpen && !compact ? 'bi-file-workspace' : 'contents'}>
        <main className="conversation new-task flex min-h-full min-w-0 flex-col items-center justify-center overflow-auto bg-background px-5 py-10">
          <div className="hero flex w-full max-w-[740px] flex-col gap-6">
            <div className="flex flex-col items-center text-center">
              <span className="bi-teal-pill mb-3">
                <Sparkles className="h-3.5 w-3.5" aria-hidden="true" />
                <span>智能问数与研报工作台</span>
              </span>
              <h2 className="m-0 text-2xl font-bold tracking-tight text-foreground sm:text-3xl">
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
              {(filePin ? fileShortcuts(file) : questionShortcuts(choices, pinned)).map((s) => (
                <button
                  type="button"
                  key={s.text}
                  disabled={busy}
                  onClick={() => {
                    setText(s.text)
                    requestAnimationFrame(() => box.current?.focus())
                  }}
                  className="max-w-full cursor-pointer rounded-full border border-border bg-surface px-3.5 wrap-anywhere py-1.5 text-xs font-medium text-foreground shadow-2xs transition-[border-color,background-color] duration-150 hover:border-foreground/40 hover:bg-surface-secondary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
                >
                  {s.label}
                </button>
              ))}
            </div>

            {removing && (
              <DeleteDialog
                title="删除常用问题"
                name={removing.question}
                onClose={() => setRemoving(null)}
                onConfirm={() => removeSaved(removing.id)}
              >
                此问题将从常用列表移除，历史会话会保留。
              </DeleteDialog>
            )}
            {!filePin && saved.length > 0 && (
              <div
                className="saved rounded-xl border border-separator bg-surface p-4 shadow-2xs"
                role="group"
                aria-label="我的常用问题"
              >
                <div className="mb-3 flex items-center justify-between gap-2">
                  <h3 className="m-0 flex items-center gap-1.5 text-xs font-semibold tracking-wide text-muted uppercase">
                    <Bookmark className="h-3.5 w-3.5 text-foreground" aria-hidden="true" />
                    <span>我的常用问题</span>
                  </h3>
                  <button
                    type="button"
                    className="link cursor-pointer border-0 bg-transparent px-1.5 py-0.5 text-xs font-medium text-foreground hover:underline"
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
                        className="cursor-pointer rounded-lg border border-separator bg-background px-3 py-1.5 text-left text-xs text-foreground transition-colors hover:border-foreground/30 hover:bg-surface-secondary"
                      >
                        {q.question}
                      </button>
                      {managing && (
                        <button
                          type="button"
                          className="link inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-danger hover:bg-danger-soft"
                          aria-label={`删除常用问题「${q.question}」`}
                          aria-haspopup="dialog"
                          onClick={() => setRemoving(q)}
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
        {fileEditor}
      </div>
    )
  }

  return (
    <main className="conversation relative flex h-full min-h-0 flex-col bg-background">
      {business && business.session === current && (
        <Suspense fallback={<p role="status">加载业务对象…</p>}>
          <BusinessDialog
            {...business}
            close={() => {
              setBusiness(null)
              requestAnimationFrame(() => box.current?.focus())
            }}
            done={() => {
              setFocusedTurnPref({ sid: current, index: null })
              setAtBottom(true)
            }}
          />
        </Suspense>
      )}
      <div
        className={`bi-split-workspace ${panelOpen && !compact ? 'bi-file-workspace' : artifactVisible ? '' : 'bi-split-single'}`}
      >
        <section className="bi-dialogue-pane relative">
          <header className="conversation-head flex h-[52px] shrink-0 items-center gap-2 border-b border-separator bg-surface px-5">
            <h2 className="m-0 truncate text-sm font-semibold tracking-tight text-foreground">
              {session.title}
            </h2>
            <SessionMenu
              besideTitle
              session={session}
              onChanged={onChanged}
              onDeleted={onDeleted}
            />
            {pinned.length > 0 && (
              <span className="hidden min-w-0 items-center gap-1 rounded-md bg-surface-secondary px-2 py-0.5 text-[11.5px] font-medium text-muted sm:inline-flex">
                <Database className="h-3 w-3 shrink-0" aria-hidden="true" />
                <span className="truncate">{pinned.map((d) => d.name).join('、')}</span>
              </span>
            )}
            {activeArtifact && !artifactVisible && !panelOpen && (
              <button
                ref={reportButton}
                type="button"
                onClick={() => showArtifact(true)}
                className="ml-auto inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-foreground transition-colors hover:bg-surface-secondary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
              >
                <PanelRight className="h-3.5 w-3.5" aria-hidden="true" />
                <span>研报视图</span>
              </button>
            )}
          </header>

          <div
            className="turns min-h-0 flex-1 overflow-y-auto px-6 pt-5 pb-6"
            ref={scroller}
            onScroll={(e) => {
              const el = e.currentTarget
              setAtBottom(el.scrollHeight - el.scrollTop - el.clientHeight < BOTTOM_SLACK)
            }}
          >
            <div
              className={`column mx-auto flex w-full flex-col gap-7 ${
                artifactVisible ? 'max-w-[720px]' : 'max-w-[820px]'
              }`}
              aria-live="polite"
            >
              {turns.map((t, i) => {
                const turnFile = messageDatasets(t.user).find((d) => isQuestionFile(d.key))
                const hasTurnArtifact = artifactsByTurn.has(i)
                const turnCtx: TurnContext = hasTurnArtifact
                  ? {
                      ...baseCtx,
                      artifactActive: artifactVisible && selectedArtifactIndex === i,
                      onFocusArtifact: () => {
                        setFocusedTurnPref({ sid: current, index: i })
                        setArtifactPref({ sid: current, open: true })
                      },
                    }
                  : baseCtx
                const matching = turnFile?.key === filePin?.key
                return (
                  <div className="turn flex flex-col gap-4" key={t.user?.seq ?? `t${i}`}>
                    <UserMessage turn={t} />
                    <ErrorBoundary
                      compact
                      title="回复渲染异常"
                      failureAction={<OperationButton id={operationOf(t)} />}
                      resetKey={operationOf(t)}
                      onFailure={() => {
                        const id = operationOf(t)
                        if (id) delivery.failed(id)
                      }}
                    >
                      <AssistantTurn
                        turn={t}
                        ctx={
                          matching
                            ? turnCtx
                            : {
                                ...turnCtx,
                                onAsk: () => setError('当前数据范围已更换，请在输入框重新提问。'),
                                onRevise: undefined,
                              }
                        }
                      />
                      <DeliveryMarker tracker={delivery} turn={t} />
                    </ErrorBoundary>
                  </div>
                )
              })}
            </div>
          </div>

          {/* 输入区高度随附件和草稿变化，回到底部按钮跟随停靠区上沿。 */}
          <div className="relative shrink-0">
            {!atBottom && (
              <Button
                type="button"
                variant="secondary"
                size="sm"
                isIconOnly
                className="to-bottom absolute right-6 bottom-2 z-10 rounded-full border border-border bg-surface text-foreground shadow-md"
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
          </div>
          <div className="dock shrink-0 border-t border-separator bg-background px-6 py-3">
            <div
              className={`column mx-auto w-full ${
                artifactVisible ? 'max-w-[720px]' : 'max-w-[820px]'
              }`}
            >
              {composer(false)}
              {waitingForStream && (
                <p role="status" className="mt-2 mb-0 text-xs text-muted">
                  会话连接过于频繁，正在等待自动重连。已提交的问题无需重发。
                </p>
              )}
              {delayed && !waitingForStream && (
                <p className="error mt-2 mb-0" role="alert">
                  已提交，但尚未收到会话更新。请刷新查看结果，避免重复发送。
                </p>
              )}
              {submission?.sid === current &&
                !events.some(
                  (e) => e.operationId === submission.id && e.type !== 'settlement_proposed',
                ) && <OperationButton id={submission.id} />}
              {error && (
                <p className="error mt-2 mb-0" role="alert">
                  {error}
                </p>
              )}
            </div>
          </div>
        </section>

        {fileEditor}
        {artifactVisible && activeArtifact && (
          <ErrorBoundary
            title="研报面板渲染异常"
            onFailure={() => {
              const turn = turns[activeArtifact.turnIndex]
              const id = turn && operationOf(turn)
              if (id) delivery.failed(id)
            }}
            compact
            resetKey={`${current ?? 'new'}-${activeArtifact.turnIndex}`}
          >
            <ResearchArtifactPane
              key={`${current ?? 'new'}-${activeArtifact.turnIndex}`}
              snapshot={activeArtifact}
              datasetNames={datasetNames}
              onOpenAnalysis={
                messageDatasets(turns[activeArtifact.turnIndex]?.user ?? null).some((d) =>
                  isQuestionFile(d.key),
                )
                  ? undefined
                  : onOpenAnalysis
              }
              compact={compact}
              closeRef={closeReport}
              onClose={() => showArtifact(false)}
            />
          </ErrorBoundary>
        )}
      </div>
    </main>
  )
}
