import type { DataFreshness } from './freshness'
export interface DemoUser {
  name: string
  roles: string[]
  clearance: number
}

export interface SessionInfo {
  id: string
  title: string
  createdAt: string
  pinned?: boolean
}

export interface SessionEvent {
  sessionId: string
  seq: number
  type: string
  payload: Record<string, unknown>
  at: string
}

export interface Column {
  name: string
  role: 'dimension' | 'metric' | 'time' | 'compare' | string
  /** Semantic reference, e.g. "dim:area" or "metric:gmv". */
  ref?: string
  label: string
  unit?: string
  format?: string
  caliber?: string
}

export interface QueryResult {
  status: string
  columns: Column[]
  rows: Record<string, unknown>[]
  /** The grand total row, when asked for. */
  total?: Record<string, unknown> | null
  rowCount: number
  truncated: boolean
  resultId: string
  warnings: string[]
  lineage: { calibers: string[]; datasets: string[]; unverified: boolean }
  cached?: boolean
  sql?: string
  freshness?: DataFreshness[]
}

export interface ChartSpec {
  type: 'line' | 'bar' | 'kpi' | 'table' | string
  x: string | null
  y: string[]
  series: string | null
  percent: boolean
}

export interface TaskNode {
  id: string
  title: string
  tool: string
  status: string
  dependsOn: string[]
  summary: string | null
  error: string | null
}

export interface PlanEdits {
  addDimensions: string[]
  removeNodes: string[]
}

export interface Claim {
  text: string
  kind: 'FACT' | 'INFERENCE'
}

export interface Report {
  title: string
  conclusion: string
  claims: Claim[]
}

export interface Review {
  verdict: 'PASS' | 'INSUFFICIENT_EVIDENCE' | 'FAIL'
  credibility: 'HIGH' | 'MEDIUM' | 'LOW'
  issues: { claim: number; severity: string; problem: string }[]
  checkedFigures: number
}

export interface Catalog {
  version: number
  metrics: {
    key: string
    name: string
    synonyms: string[]
    description: string
    domain: string
    unit: string
    defaultCaliber: string
  }[]
  dimensions: {
    key: string
    name: string
    synonyms: string[]
    values: string[]
    /** The coarser dimension this one rolls up to (省份 → 大区): drilling goes parent → child. */
    parent?: string | null
  }[]
  verifiedQuestions: string[]
}

export interface SettlementCard {
  id: string
  type: string
  status: string
  title: string
  proposedBy: string
  evidence: string
  caliber: string | null
  replay: { caliber: string; maxAbsChange: number; rows: unknown[] } | null
}
