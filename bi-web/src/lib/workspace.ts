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

export type TurnStatus = 'running' | 'done' | 'confirm' | 'clarify' | 'error'

export const TURN_STATUS: Record<TurnStatus, string> = {
  running: '执行中',
  done: '执行完毕',
  confirm: '等你确认',
  clarify: '需要澄清',
  error: '出错',
}

export interface TurnStep {
  label: string
  state: 'todo' | 'running' | 'done' | 'failed'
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

const NODE_STATE: Record<string, TurnStep['state']> = {
  node_started: 'running',
  node_done: 'done',
  node_failed: 'failed',
  node_abandoned: 'failed',
}

/** Plan nodes with their latest state, by plan id. */
export function planNodes(events: SessionEvent[]): Record<string, TaskNode[]> {
  const nodes: Record<string, TaskNode[]> = {}
  for (const e of events) {
    const id = e.payload.planId
    if (typeof id === 'string' && Array.isArray(e.payload.nodes)) {
      nodes[id] = (e.payload.nodes as TaskNode[]).map((n) => ({ ...n }))
    }
  }
  const status: Record<string, string> = {
    node_started: 'RUNNING',
    node_done: 'DONE',
    node_failed: 'FAILED',
    node_abandoned: 'ABANDONED',
  }
  for (const e of events) {
    const next = status[e.type]
    if (!next) continue
    for (const list of Object.values(nodes)) {
      const node = list.find((n) => n.id === e.payload.node)
      if (!node) continue
      node.status = next
      if (typeof e.payload.summary === 'string') node.summary = e.payload.summary
    }
  }
  return nodes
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
  const awaiting = last.payload.awaiting
  if (awaiting === 'clarification') return 'clarify'
  if (awaiting === 'plan') return 'confirm'
  if (replies.some((e) => e.type === 'error')) return 'error'
  return 'done'
}

function steps(replies: SessionEvent[], running: boolean): TurnStep[] {
  const has = (type: string) => replies.some((e) => e.type === type)
  const out: TurnStep[] = [{ label: '理解问题', state: has('intent') ? 'done' : 'todo' }]
  const plan = replies.find((e) => e.type === 'plan_proposed')
  if (plan && Array.isArray(plan.payload.nodes)) {
    const state: Record<string, TurnStep['state']> = {}
    const summary: Record<string, string> = {}
    for (const e of replies) {
      const s = NODE_STATE[e.type]
      if (s && typeof e.payload.node === 'string') {
        state[e.payload.node] = s
        if (typeof e.payload.summary === 'string') summary[e.payload.node] = e.payload.summary
      }
    }
    for (const n of plan.payload.nodes as TaskNode[]) {
      out.push({ label: n.title, state: state[n.id] ?? 'todo', summary: summary[n.id] })
    }
    out.push({ label: '审查结论', state: has('review') ? 'done' : 'todo' })
  } else {
    const answered = has('answer') || has('clarification') || has('out_of_scope')
    out.push({ label: '查询数据', state: answered ? 'done' : 'todo' })
    out.push({ label: '生成图表与结论', state: has('answer') ? 'done' : 'todo' })
  }
  if (has('error')) {
    const first = out.find((s) => s.state !== 'done')
    if (first) first.state = 'failed'
  } else if (running) {
    const first = out.find((s) => s.state === 'todo')
    if (first) first.state = 'running'
  }
  return out
}

/** Splits a session's events into turns: each user message with the assistant's events after it. */
export function groupTurns(events: SessionEvent[]): Turn[] {
  const turns: { user: SessionEvent | null; replies: SessionEvent[] }[] = []
  for (const e of events) {
    const last = turns.at(-1)
    if (e.type === 'user_message') {
      turns.push({ user: e, replies: [] })
    } else if (last) {
      last.replies.push(e)
    } else {
      turns.push({ user: null, replies: [e] })
    }
  }
  return turns.map(({ user, replies }) => {
    const s = status(replies)
    return {
      user,
      replies,
      status: s,
      steps: steps(replies, s === 'running'),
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
  return list.flatMap((d) =>
    d && typeof d === 'object' && typeof d.key === 'string' && typeof d.name === 'string'
      ? [{ key: d.key, name: d.name }]
      : [],
  )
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

/** Datasets whose name, key or one of whose metrics contains the query. */
export function filterChoices(choices: DataChoice[], query: string): DataChoice[] {
  const q = query.trim().toLowerCase()
  if (!q) return choices
  return choices.filter(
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
  return keys.map((k) => names.get(k) ?? k).join('、')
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

/** Shortcuts under the empty composer: a label and the question it puts in the box. */
export const SHORTCUTS: { label: string; text: string }[] = [
  { label: '异常诊断', text: '为什么上周华东GMV下滑了' },
  { label: '趋势分析', text: '近8周GMV趋势' },
  { label: '对比分析', text: '上周各大区GMV环比' },
]
