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

/** A conversation found by a search. */
export interface SessionHit {
  session: SessionInfo
  /** The latest question with the text; null when only the title has it. */
  question?: string | null
}

export interface SessionEvent {
  operationId?: string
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

export interface ResolvedTimePeriod {
  start: string
  end: string
}

export interface ResolvedTime {
  start: string
  end: string
  compare?: Record<string, ResolvedTimePeriod>
  timezone?: string
  calendar?: string
  /** 只统计其中某类日期。 */
  only?: { kind: string; dates: string[] }
}

export interface MetricTrace {
  key: string
  name: string
  caliberId: string
  version: number
  source: 'DEFAULT' | 'PERSONAL' | 'EXPLICIT' | string
  role: 'PRIMARY' | 'COMPONENT' | string
  dataset: string
  datasetName: string
  table: string
  summary: string
  formula?: string | null
  timeField: string
  additivity: string
  approver?: string | null
  inputs?: string[]
}

export interface FieldInput {
  parent: string
  key: string
  name: string
  table: string
  column: string
  calculated: boolean
  joinInfo?: string | null
}

export interface FieldTrace {
  metricKeys?: string[]
  operation?: string | null
  inputs?: FieldInput[]
  role: 'METRIC' | 'CALIBER_FILTER' | 'TIME' | 'DIMENSION' | 'QUERY_FILTER' | 'ROW_POLICY' | string
  dataset: string
  datasetName: string
  fieldKey: string
  fieldName: string
  table: string
  column: string
  calculated?: boolean
  joinInfo?: string | null
  rule: string
  masked?: boolean
}

export interface QueryLineage {
  calibers: string[]
  datasets: string[]
  unverified: boolean
  queryFingerprint?: string
  sqlHash?: string
  resolvedTime?: ResolvedTime | null
  dataAsOf?: string
  aclFingerprint?: string
  modelVersion?: number
  metrics?: MetricTrace[]
  fields?: FieldTrace[]
  rowFilters?: string[]
  maskedFields?: string[]
  sqlParams?: string[]
}

export interface StepLineage {
  nodeId: string
  title: string
  tool: string
  lineage: QueryLineage
  sql?: string
  freshness?: DataFreshness[]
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
  lineage: QueryLineage
  cached?: boolean
  sql?: string
  freshness?: DataFreshness[]
  quality?: import('./quality').QueryQuality | null
}

export interface ChartSpec {
  type: 'line' | 'bar' | 'kpi' | 'table' | string
  x: string | null
  y: string[]
  series: string | null
  percent: boolean
  /** The result column that ranks the bars; drawn in rank order when set. */
  rank?: string
  /** Metrics drawn thinner, behind the moving average computed from them. */
  faint?: string[]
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
  createdAt?: string
  id: string
  type: string
  status: string
  title: string
  proposedBy: string
  /** The user's words; empty once their conversation is deleted. */
  evidence: string
  /** The steward who confirmed or rejected it. */
  confirmedBy: string | null
  caliber: string | null
  replay: {
    caliber: string
    maxAbsChange: number
    rows: unknown[]
    /** 结果过多、没有比较的已验证问句 */
    incomplete?: string[]
  } | null
}
