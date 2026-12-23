import { type Choice } from './conversation'
import { type Mode, rate } from './hints'

export interface ChoiceCounts {
  mode: Mode
  checks: number
  picked: number
  asked: number
  switched: number
}

/** Whether the system picks the dataset when a question names none. */
export interface ChoiceView {
  canManage: boolean
  mode: Mode
  revision: number
  actor?: string | null
  changedAt?: string | null
  counts: ChoiceCounts[]
}

interface Named {
  key: string
  name: string
}

export interface UsedDataset extends Named {
  others: Named[]
}

const named = (v: unknown): v is Named =>
  typeof v === 'object' &&
  v !== null &&
  typeof (v as Named).key === 'string' &&
  typeof (v as Named).name === 'string'

/** The dataset an answer used although the question named none, or null. */
export function usedDataset(p: Record<string, unknown>): UsedDataset | null {
  if (!named(p.dataset)) return null
  const { key, name } = p.dataset
  const others = (p.dataset as unknown as Record<string, unknown>).others
  return { key, name, others: Array.isArray(others) ? (others as unknown[]).filter(named) : [] }
}

/** Asks the same question of another dataset. */
export function datasetChoice(question: string, d: Named): Choice {
  return { kind: 'dataset', text: question, value: d.key, label: d.name }
}

/** 「判断 12 次：直接选用 8 次，请用户选择 3 次；选用后被换掉 1 次（12.5%）」 */
export function choiceSummary(c: ChoiceCounts): string {
  if (c.mode === 'SHADOW') {
    return `判断 ${c.checks} 次：本来会直接选用 ${c.picked} 次，请用户选择 ${c.asked} 次`
  }
  return `判断 ${c.checks} 次：直接选用 ${c.picked} 次，请用户选择 ${c.asked} 次；选用后被换掉 ${c.switched} 次（${rate(c.switched, c.picked)}）`
}
