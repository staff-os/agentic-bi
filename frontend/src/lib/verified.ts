import type { QueryResult } from './types'

export type VerifiedStatus = 'ACTIVE' | 'NEEDS_REVIEW' | 'DISABLED'

/** A question that is answered with a query a steward checked. */
export interface VerifiedQuestion {
  id: string
  question: string
  status: VerifiedStatus
  metrics: string[]
  /** From the deployed catalog: read-only here, used by every tenant. */
  shared: boolean
  verifiedBy: string
  lastVerified?: string | null
}

export type WordingKind = 'corrected' | 'original'

export interface VerifiedWording {
  kind: WordingKind
  text: string
  /** Why these words cannot be published; absent when they can. */
  problem?: string | null
}

export interface VerifiedTrial {
  question: string
  /** The query as semq/v1 JSON, sent back unchanged to publish it. */
  query: string
  conditions: string[]
  notes: string[]
  engine?: string | null
  result: QueryResult
  modelVersion: number
  wordings: VerifiedWording[]
}

export interface PublishVerified {
  question: string
  query: string
  modelVersion: number
  wordings: WordingKind[]
}

export const VERIFIED_STATUS: Record<VerifiedStatus, string> = {
  ACTIVE: '已生效',
  NEEDS_REVIEW: '待复核',
  DISABLED: '已停用',
}

export const WORDING_LABEL: Record<WordingKind, string> = {
  corrected: '修正后的问句',
  original: '提问人的原话',
}

/** The words checked when a trial comes back: everything that can be published. */
export function publishable(trial: VerifiedTrial): WordingKind[] {
  return trial.wordings.filter((w) => !w.problem).map((w) => w.kind)
}

/** The query indented for reading; as it is when it is not JSON. */
export function prettyQuery(query: string): string {
  try {
    return JSON.stringify(JSON.parse(query), null, 2)
  } catch {
    return query
  }
}
