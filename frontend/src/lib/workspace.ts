import { isQuestionFile } from './questionFiles'
import { formatCell } from './format'
import type { PanelDataset, PanelMetric } from './analysis'
import type { ChartSpec, QueryResult, SessionEvent, TaskNode } from './types'

/** Most datasets a conversation can be limited to (the server refuses more). */
export const MAX_PINNED = 3

/** A dataset a question is limited to. */
export interface PinnedDataset {
  key: string
  name: string
}

export type TurnStatus =
  'running' | 'done' | 'confirm' | 'clarify' | 'error' | 'stopped' | 'interrupted'

export const TURN_STATUS: Record<TurnStatus, string> = {
  running: '执行中',
  done: '执行完毕',
  stopped: '已停止',
  interrupted: '未收到完整回复',
  confirm: '等你确认',
  clarify: '需要澄清',
  error: '出错',
}

export interface TurnStep {
  label: string
  state: 'todo' | 'running' | 'done' | 'failed' | 'skipped'
  summary?: string
}

/** One question and everything the assistant did about it. */
export interface Turn {
  /** The user's message, or null for events logged before any message. */
  user: SessionEvent | null
  /** The assistant's events of this turn, in order. */
  replies: SessionEvent[]
  status: TurnStatus
  steps: TurnStep[]
  /** When the assistant started on it. */
  at: string
}

/** Events that only move the turn along and have no body of their own. */
const SILENT = new Set([
  'intent',
  'turn_done',
  'plan_confirmed',
  'node_started',
  'node_done',
  'node_failed',
  'node_abandoned',
])

const NODE_STATUS = new Map([
  ['node_started', 'RUNNING'],
  ['node_done', 'DONE'],
  ['node_failed', 'FAILED'],
  ['node_abandoned', 'ABANDONED'],
])

// 按事件顺序重放，确认或编辑计划时用新快照覆盖旧结果。
// 旧版本的节点事件没有计划编号，只能归到本轮最近的计划，不能跨提问回填。
export function planNodes(events: SessionEvent[]): Record<string, TaskNode[]> {
  const plans = new Map<string, TaskNode[]>()
  let legacyPlan: string | undefined
  for (const { type, payload } of events) {
    if (type === 'user_message' || type === 'turn_done') legacyPlan = undefined
    const id = typeof payload.planId === 'string' ? payload.planId : undefined
    if (type === 'plan_proposed' || type === 'plan_confirmed') {
      legacyPlan = id
      if (id && Array.isArray(payload.nodes)) {
        plans.set(
          id,
          (payload.nodes as TaskNode[]).map((n) => ({ ...n })),
        )
      }
      continue
    }
    const status = NODE_STATUS.get(type)
    if (!status) continue
    const owner = payload.planId === undefined ? legacyPlan : id
    const nodes = owner ? plans.get(owner) : undefined
    if (!nodes) continue
    const affected =
      type === 'node_abandoned' && Array.isArray(payload.nodes) ? payload.nodes : [payload.node]
    for (const node of nodes) {
      if (!affected.includes(node.id)) continue
      node.status = status
      node.summary =
        type === 'node_done' && typeof payload.summary === 'string' ? payload.summary : null
      const error = type === 'node_abandoned' ? payload.why : payload.error
      node.error = typeof error === 'string' ? error : null
    }
  }
  return Object.fromEntries(plans)
}

/** 只有明确等待人工确认、尚未执行的计划可以提交。旧事件缺少标志时以等待状态为准。 */
export function canConfirmPlan(
  requiresConfirmation: unknown,
  status: TurnStatus | undefined,
  confirmed: boolean,
  nodes: TaskNode[],
): boolean {
  return (
    status === 'confirm' &&
    (requiresConfirmation === true || requiresConfirmation === undefined) &&
    !confirmed &&
    nodes.length > 0 &&
    nodes.every((n) => n.status === 'TODO')
  )
}

/** Plans the user has confirmed. */
export function confirmedPlans(events: SessionEvent[]): Set<string> {
  const out = new Set<string>()
  for (const e of events) {
    if (e.type === 'plan_confirmed' && typeof e.payload.planId === 'string') {
      out.add(e.payload.planId)
    }
  }
  return out
}

function status(replies: SessionEvent[]): TurnStatus {
  const last = replies[replies.length - 1]
  if (!last || last.type !== 'turn_done') return 'running'
  if (last.payload.stopped === true) return 'stopped'
  const awaiting = last.payload.awaiting
  if (awaiting === 'clarification' || awaiting === 'business_choice') return 'clarify'
  if (awaiting === 'plan' || awaiting === 'business_confirm') return 'confirm'
  if (
    replies.some((e) => e.type === 'error') ||
    (!replies.some((e) => e.type === 'review') && replies.some((e) => e.type === 'node_failed'))
  )
    return 'error'
  return 'done'
}

function steps(replies: SessionEvent[], running: boolean): TurnStep[] {
  const has = (type: string) => replies.some((e) => e.type === type)
  // 意图尚未返回时，只显示理解中的提示，避免为目录咨询预告查询步骤。
  if (running && !replies.length) return []
  if (has('business_clarification') || has('business_preview')) return []
  const intent = replies.find((e) => e.type === 'intent')?.payload
  if (
    intent &&
    !intent.next &&
    ['CHAT', 'HELP', 'DISCOVERY', 'METADATA', 'UNKNOWN'].includes(String(intent.intent))
  )
    return []
  const out: TurnStep[] = [{ label: '理解问题', state: has('intent') ? 'done' : 'todo' }]
  const plan = replies.find((e) => e.type === 'plan_proposed')
  if (plan && typeof plan.payload.planId === 'string') {
    const nodes = planNodes(replies)[plan.payload.planId] ?? []
    const states: Record<string, TurnStep['state']> = {
      DONE: 'done',
      RUNNING: 'running',
      FAILED: 'failed',
      ABANDONED: 'skipped',
    }
    for (const node of nodes) {
      const state = states[node.status] ?? 'todo'
      out.push({
        label: node.title,
        state,
        summary: state === 'skipped' ? '已跳过' : (node.summary ?? node.error ?? undefined),
      })
    }
    const skipped =
      !has('review') &&
      !running &&
      (replies.at(-1)?.payload.stopped === true ||
        nodes.some((n) => n.status === 'ABANDONED' || n.status === 'FAILED'))
    out.push({
      label: '审查结论',
      state: has('review') ? 'done' : skipped ? 'skipped' : 'todo',
      summary: skipped ? '未生成报告' : undefined,
    })
  } else {
    const answered =
      has('answer') || has('goal_progress') || has('clarification') || has('out_of_scope')
    out.push({ label: '查询数据', state: answered ? 'done' : 'todo' })
    out.push({
      label: '生成图表与结论',
      state: has('answer') || has('goal_progress') ? 'done' : 'todo',
    })
  }
  if (has('error')) {
    const first = out.find((s) => s.state !== 'done')
    if (first) first.state = 'failed'
  } else if (running && !out.some((s) => s.state === 'running')) {
    const first = out.find((s) => s.state === 'todo')
    if (first) first.state = 'running'
  }
  return out
}

/** 按提问归集会话事件。计划有编号时，延迟到达的事件归入原计划所在轮次。 */
export function groupTurns(events: SessionEvent[]): Turn[] {
  type PendingTurn = { user: SessionEvent | null; replies: SessionEvent[] }
  const turns: PendingTurn[] = []
  const owners = new Map<string, PendingTurn>()
  let legacyOwner: PendingTurn | undefined
  let current: PendingTurn | undefined
  for (const e of events) {
    if (e.type === 'user_message') {
      current = { user: e, replies: [] }
      turns.push(current)
      legacyOwner = undefined
      continue
    }
    if (!current) {
      current = { user: null, replies: [] }
      turns.push(current)
    }
    const id = typeof e.payload.planId === 'string' ? e.payload.planId : undefined
    if (e.type === 'plan_proposed' && id) owners.set(id, current)
    // 可在后续提问之后再确认之前的计划，报告和审查也应回到原提问。
    const target: PendingTurn = id
      ? (owners.get(id) ?? current)
      : NODE_STATUS.has(e.type)
        ? (legacyOwner ?? current)
        : current
    if (e.type === 'plan_confirmed' || e.type === 'plan_proposed') legacyOwner = target
    if (e.type === 'turn_done' && target === legacyOwner) legacyOwner = undefined
    target.replies.push(e)
  }
  return turns.map(({ user, replies }, index) => {
    // 口径建议可在两次提问之间到达，不代表开始新一轮执行。
    const progress = replies.filter((e) => e.type !== 'settlement_proposed')
    const suggestionsOnly = !user && !progress.length
    let s: TurnStatus = suggestionsOnly ? 'done' : status(progress)
    // 没有计划编号的空轮次无法再接收下一轮的回复。
    if (s === 'running' && index < turns.length - 1 && !progress.length) s = 'interrupted'
    return {
      user,
      replies,
      status: s,
      steps: suggestionsOnly || s === 'interrupted' ? [] : steps(progress, s === 'running'),
      at: replies[0]?.at ?? user?.at ?? '',
    }
  })
}

/** The assistant events of a turn that have a body to show. */
export function visibleReplies(turn: Turn): SessionEvent[] {
  return turn.replies.filter((e) => !SILENT.has(e.type))
}

/** The datasets a user message was limited to. */
export function messageDatasets(e: SessionEvent | null): PinnedDataset[] {
  const list = e?.payload.datasets
  if (!Array.isArray(list)) return []
  return list.flatMap((d: unknown) =>
    d &&
    typeof d === 'object' &&
    'key' in d &&
    'name' in d &&
    typeof d.key === 'string' &&
    typeof d.name === 'string'
      ? [{ key: d.key, name: d.name }]
      : [],
  )
}

/** 仅本轮已结束、仍在相同数据范围内的卡片可操作，历史事件不授予执行权限。 */
export function activeBusinessCard(
  turn: Turn | undefined,
  pinned: PinnedDataset[],
): number | undefined {
  if (!turn?.user) return
  const original = messageDatasets(turn.user)
  if (original.length !== pinned.length || original.some((d, i) => d.key !== pinned[i]?.key)) return
  const card = turn.replies.findLast(
    (e) => e.type === 'business_clarification' || e.type === 'business_preview',
  )
  if (!card || !card.payload.actionable) return
  if (card.type === 'business_preview' ? turn.status === 'confirm' : turn.status === 'clarify')
    return card.seq
}

/** The datasets of the session's latest message, restored when it is opened again. */
export function lastPinned(events: SessionEvent[]): PinnedDataset[] {
  const last = events.findLast((e) => e.type === 'user_message')
  return messageDatasets(last ?? null)
}

/** Adds a dataset to the pinned ones; refuses duplicates and more than {@link MAX_PINNED}. */
export function pin(
  list: PinnedDataset[],
  d: PinnedDataset,
): { list: PinnedDataset[]; refused: string | null } {
  if (list.some((x) => x.key === d.key)) return { list, refused: null }
  if (isQuestionFile(d.key) || list.some((p) => isQuestionFile(p.key)))
    return { list: [d], refused: null }
  if (list.length >= MAX_PINNED) {
    return { list, refused: `最多限定 ${MAX_PINNED} 份数据，请先移除一份` }
  }
  return { list: [...list, d], refused: null }
}

/**
 * The text typed after an {@code @} that starts a word, up to the caret; null when the caret is not
 * in such a mention (an e-mail address does not count).
 */
export function mentionAt(text: string, caret: number): { start: number; query: string } | null {
  const before = text.slice(0, caret)
  const at = before.lastIndexOf('@')
  if (at < 0) return null
  if (at > 0 && !/\s/.test(before.charAt(at - 1))) return null
  const query = before.slice(at + 1)
  if (/\s/.test(query) || query.length > 20) return null
  return { start: at, query }
}

/** Removes the mention ending at the caret; returns the text and where the caret goes. */
export function dropMention(
  text: string,
  caret: number,
  start: number,
): { text: string; caret: number } {
  return { text: text.slice(0, start) + text.slice(caret), caret: start }
}

/** A dataset in the data picker, with the metrics it has. */
export interface DataChoice extends PinnedDataset {
  domain: string
  metrics: string[]
}

/** The datasets a user can ask about, with their metric names. */
export function dataChoices(datasets: PanelDataset[], metrics: PanelMetric[]): DataChoice[] {
  return datasets.map((d) => ({
    key: d.key,
    name: d.name,
    domain: d.domain,
    metrics: metrics.filter((m) => m.datasets.includes(d.key)).map((m) => m.name),
  }))
}

// 保留旧会话的范围，避免数据集失效后悄悄扩大提问范围。
export function unavailablePinned(
  pinned: PinnedDataset[],
  choices: DataChoice[] | null,
): PinnedDataset | undefined {
  if (!choices) return undefined
  return pinned.find((d) => !choices.some((c) => c.key === d.key && c.metrics.length > 0))
}

/** 只允许选择存在可用指标的数据集。 */
export function filterChoices(choices: DataChoice[], query: string): DataChoice[] {
  const q = query.trim().toLowerCase()
  const available = choices.filter((c) => c.metrics.length > 0)
  if (!q) return available
  return available.filter(
    (c) =>
      c.name.toLowerCase().includes(q) ||
      c.key.toLowerCase().includes(q) ||
      c.metrics.some((m) => m.toLowerCase().includes(q)),
  )
}

/** An answer as plain text: the conclusion, then the table with tab-separated columns. */
export function answerText(text: string, result: QueryResult | undefined): string {
  if (!result || result.columns.length === 0) return text
  const header = result.columns.map((c) => c.label || c.name).join('\t')
  const rows = result.rows.map((r) =>
    result.columns.map((c) => formatCell(r[c.name], c)).join('\t'),
  )
  return [text, '', header, ...rows].join('\n')
}

/** The names of the datasets an answer read, from their keys. */
export function sourceNames(keys: string[], names: ReadonlyMap<string, string>): string {
  return keys.map((k) => names.get(k) ?? (isQuestionFile(k) ? '上传文件' : k)).join('、')
}

/**
 * How an answer is shown first: trends as a chart, rankings and breakdowns as a table (the chart is
 * one click away); null when there is no chart to switch to (a single number, or no x axis).
 */
export function defaultView(chart: ChartSpec | undefined): 'chart' | 'table' | null {
  if (!chart?.x || chart.type === 'table' || chart.type === 'kpi') return null
  return chart.type === 'line' ? 'chart' : 'table'
}

/** The greeting on a new task. */
export function greeting(name: string): string {
  return name ? `你好，${name}` : '你好'
}

// 快捷问题只使用当前用户可查询且处于限定范围内的指标。
export function questionShortcuts(choices: DataChoice[] | null, pinned: PinnedDataset[]) {
  const available =
    choices
      ?.filter((c) => !pinned.length || pinned.some((d) => d.key === c.key))
      .flatMap((c) => c.metrics) ?? []
  const name = available.includes('GMV') ? 'GMV' : available[0]
  if (!name) return []
  return [
    { label: '异常诊断', text: `为什么上周${name}变化了` },
    { label: '趋势分析', text: `近8周${name}趋势` },
    { label: '对比分析', text: `上周${name}环比` },
  ]
}
