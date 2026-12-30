/** 统一语义工作台、AI 建模草案与创建前防重检测类型定义。 */

export interface WorkbenchSummary {
  domainCount: number
  datasetCount: number
  metricCount: number
  dimensionCount: number
  logicalViewCount: number
  ontologyObjectCount: number
  ontologyRelationCount: number
  pendingReviewCount: number
}

export interface DomainCard {
  key: string
  name: string
  datasetCount: number
  metricCount: number
  dimensionCount: number
  ontologyObjectCount: number
  ontologyRelationCount: number
  sampleMetrics: string[]
}

export interface WorkbenchView {
  version: number
  summary: WorkbenchSummary
  domains: DomainCard[]
}

export type DuplicateMatchType = 'EXACT_CALIBER' | 'SIMILAR_CALIBER' | 'SIMILAR_NAME'
export type DuplicateSuggestion = 'REUSE_EXISTING' | 'NEW_CALIBER_VERSION' | 'CONFIRM_DISTINCT'

export interface DuplicateMatch {
  metricKey: string
  metricName: string
  domain: string
  matchType: DuplicateMatchType
  score: number
  reason: string
  caliberSummary: string
  suggestion: DuplicateSuggestion
}

export interface DuplicateCheckRequest {
  excludeKey?: string | null
  name?: string | null
  synonyms?: string[]
  dataset?: string | null
  aggregation?: { fn: string; field: string } | null
  numerator?: { fn: string; field: string } | null
  denominator?: { fn: string; field: string } | null
  filters?: { field: string; op: string; values: unknown[] }[]
  timeField?: string | null
  expression?: string | null
}

export interface AiDraftRequest {
  prompt: string
  datasetKeys?: string[]
  domain?: string | null
}

export interface MatchedDataset {
  key: string
  name: string
  domain: string
  baseTable: string
  fieldCount: number
  baseFilterCount: number
}

export interface SuggestedMetric {
  datasetKey: string
  datasetName: string
  suggestedKey: string
  suggestedName: string
  fieldKey: string
  function: string
  timeField: string
  duplicates: DuplicateMatch[]
}

export interface SuggestedBaseFilter {
  datasetKey: string
  datasetName: string
  fieldKey: string
  fieldName: string
  recommendedOp: string
  rationale: string
}

export interface AiDraftResponse {
  matchedDatasets: MatchedDataset[]
  suggestedMetrics: SuggestedMetric[]
  suggestedBaseFilters: SuggestedBaseFilter[]
  notices: string[]
}

export const DUPLICATE_MATCH_LABEL: Record<DuplicateMatchType, string> = {
  EXACT_CALIBER: '口径完全一致',
  SIMILAR_CALIBER: '同字段相近口径',
  SIMILAR_NAME: '名称高度相似',
}

export const DUPLICATE_SUGGESTION_LABEL: Record<DuplicateSuggestion, string> = {
  REUSE_EXISTING: '建议直接复用',
  NEW_CALIBER_VERSION: '建议新增口径版本',
  CONFIRM_DISTINCT: '请确认业务区分',
}

export interface ViewColumn {
  name: string
  dataType: string
  description: string
  visible: boolean
}

export interface LogicalView {
  key: string
  name: string
  description: string
  domain: string
  dataSource: string
  sql: string
  columns: ViewColumn[]
  owner: string
  revision: number
}

export interface LogicalViewRequest {
  key: string
  name: string
  description?: string
  domain: string
  dataSource: string
  sql: string
  columns: ViewColumn[]
  expectedRevision?: number | null
}

export interface YamlExportResponse {
  version: number
  schemaVersion: string
  yaml: string
}

export interface YamlValidationIssue {
  kind: string
  key: string
  level: string
  message: string
}

export interface YamlDiffEntry {
  kind: string
  key: string
  action: 'CREATE' | 'UPDATE' | 'UNCHANGED'
  summary: string
}

export interface YamlDuplicateReport {
  metricKey: string
  matches: DuplicateMatch[]
}

export interface YamlValidationResult {
  valid: boolean
  topologicalOrder: string[]
  issues: YamlValidationIssue[]
  diffs: YamlDiffEntry[]
  duplicates: YamlDuplicateReport[]
}

export interface YamlImportResponse {
  valid: boolean
  logicalViewsApplied: number
  pendingGovernanceDiffs: YamlDiffEntry[]
  duplicates: YamlDuplicateReport[]
  notices: string[]
}
