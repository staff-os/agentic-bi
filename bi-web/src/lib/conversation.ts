import type { SessionEvent } from './types'

/** One chip of an answer's understanding; `remove` is the follow-up that takes it away. */
export interface Condition {
  kind: string
  label: string
  remove?: string | null
}

/** What a follow-up kept from the previous answer, brought and took away. */
export interface FollowUpInfo {
  inherited: string[]
  changed: string[]
  removed: string[]
}

export interface ClarifyOption {
  label: string
  value: string
}

/** An option picked on a clarification, sent back with the original words. */
export interface Choice {
  kind: string
  text: string
  value: string
  label: string
}

export interface AskOptions {
  modelId?: string
  /** Ask without the previous answer as context. */
  fresh?: boolean
  choice?: Choice
  /** Keys of the datasets the question is limited to. */
  datasets?: string[]
}

export interface SavedQuestion {
  id: string
  question: string
  createdAt: string
}

export interface AnswerFeedback {
  sessionId: string
  seq: number
  owner: string
  question: string
  standalone: string
  understood: string
  rating: 'up' | 'down'
  reason?: string | null
  comment?: string | null
  updatedAt: string
}

export const REASONS = [
  { value: 'metric', label: '指标不对' },
  { value: 'filter', label: '筛选或拆分不对' },
  { value: 'time', label: '时间不对' },
  { value: 'number', label: '数字不对' },
  { value: 'other', label: '其他' },
] as const

export function reasonLabel(value: string | null | undefined): string {
  return REASONS.find((r) => r.value === value)?.label ?? '—'
}

const strings = (v: unknown): string[] =>
  Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : []

/** The parts of an answer event that drive follow-ups. */
export function answerExtras(p: Record<string, unknown>): {
  conditions: Condition[]
  followUp: FollowUpInfo | null
  suggestions: string[]
  standalone: string | null
  /** No figure was found; the text says why and the suggestions do have some. */
  empty: boolean
} {
  const conditions = Array.isArray(p.conditions)
    ? (p.conditions as unknown[]).filter(
        (c): c is Condition =>
          typeof c === 'object' && c !== null && typeof (c as Condition).label === 'string',
      )
    : []
  const f = p.followUp as Record<string, unknown> | undefined
  return {
    conditions,
    followUp:
      f && typeof f === 'object'
        ? {
            inherited: strings(f.inherited),
            changed: strings(f.changed),
            removed: strings(f.removed),
          }
        : null,
    suggestions: strings(p.suggestions),
    standalone: typeof p.standalone === 'string' && p.standalone ? p.standalone : null,
    empty: p.empty === true,
  }
}

/** 沿用上一问：GMV、上周 · 本次：大区：华南 · 去掉：按大区拆分 */
export function followUpText(f: FollowUpInfo): string {
  const parts: string[] = []
  if (f.inherited.length) parts.push(`沿用上一问：${f.inherited.join('、')}`)
  if (f.changed.length) parts.push(`本次：${f.changed.join('、')}`)
  if (f.removed.length) parts.push(`去掉：${f.removed.join('、')}`)
  return parts.join(' · ')
}

/** A clarification's options; older events carry whole questions as plain strings. */
export function clarifyOptions(p: Record<string, unknown>): ClarifyOption[] {
  if (!Array.isArray(p.options)) return []
  return (p.options as unknown[]).flatMap((o): ClarifyOption[] => {
    if (typeof o === 'string') return [{ label: o, value: o }]
    if (typeof o === 'object' && o !== null) {
      const { label, value } = o as Record<string, unknown>
      if (typeof label === 'string' && typeof value === 'string') return [{ label, value }]
    }
    return []
  })
}

/** What to send when an option is picked: the original words and the choice. */
export function choiceFor(
  p: Record<string, unknown>,
  option: ClarifyOption,
): { text: string; choice?: Choice } {
  const { kind, text, original } = p
  if (typeof kind !== 'string' || typeof text !== 'string' || typeof original !== 'string') {
    return { text: option.value }
  }
  return { text: original, choice: { kind, text, value: option.value, label: option.label } }
}

/** The user's bubble: the words, the choice made and whether the context was dropped. */
export function bubbleText(p: Record<string, unknown>): string {
  let text = typeof p.text === 'string' ? p.text : ''
  if (typeof p.choice === 'string') text += `（选择：${p.choice}）`
  if (p.fresh === true) text += '（不沿用上文）'
  return text
}

/** For each answer and clarification, the user message it answers. */
export function turnContext(
  events: SessionEvent[],
): Map<number, { asked: string; fresh: boolean }> {
  const out = new Map<number, { asked: string; fresh: boolean }>()
  let asked = ''
  let fresh = false
  for (const e of events) {
    if (e.type === 'user_message') {
      asked = typeof e.payload.text === 'string' ? e.payload.text : ''
      fresh = e.payload.fresh === true
    } else if (['answer', 'clarification', 'out_of_scope'].includes(e.type)) {
      out.set(e.seq, { asked, fresh })
    }
  }
  return out
}

/** The body of a message request. */
export function messageBody(text: string, opts: AskOptions = {}): AskOptions & { text: string } {
  return {
    text,
    ...(opts.modelId ? { modelId: opts.modelId } : {}),
    ...(opts.fresh ? { fresh: true } : {}),
    ...(opts.choice ? { choice: opts.choice } : {}),
    ...(opts.datasets && opts.datasets.length > 0 ? { datasets: opts.datasets } : {}),
  }
}

/** MM-dd HH:mm in the viewer's time zone. */
export function shortTime(iso: string): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const two = (n: number) => String(n).padStart(2, '0')
  return `${two(d.getMonth() + 1)}-${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}`
}
