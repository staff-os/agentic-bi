import { questionFilesApi } from './questionFiles'
import { releaseApi } from './release'
import { businessApi } from './business'
import { reconciliationApi } from './reconciliation'
import { accountsApi } from './accounts'
import { hintApi } from './hints'
import type {
  AdmissionChange,
  AdmissionView,
  Capability,
  EvaluationDraft,
  RatedAnalysis,
  Rating,
} from './automation'
import type { ChoiceView } from './datasetChoice'
import type { HolidayView } from './holidays'
import { learningApi } from './learning'
import { ontologyApi } from './ontology'
import { modelingApi } from './modelingPlans'
import type {
  EmbeddingView,
  EmbeddingDraft,
  EmbeddingProbe,
  ModelOptions,
  ModelDraft,
  ModelOverview,
  Routing,
} from './models'
import {
  messageBody,
  type AnswerFeedback,
  type AskOptions,
  type SavedQuestion,
} from './conversation'
import type { OperationSummary, Receipt } from './diagnostics'
import { setDiagnosticsCacheScope } from './diagnosticsCache'
import { apiUrl, isPortalContext, postSessionExpired } from './portal'
import { SseParser } from './sse'
import type { SsoStart } from './sso'
import type { PublishVerified, VerifiedQuestion, VerifiedTrial } from './verified'
import type {
  AnalysisLayout,
  AnalysisRun,
  AnalysisSummary,
  FieldPanel,
  OpenedAnalysis,
  SaveAnalysis,
} from './analysis'
import { fileNameOf } from './dashboardView'
import type { DatasetQuality, QualityRule, QualitySummary } from './quality'
import type { DatasetFreshness, DelayImpact, SyncScheduleView, SyncTiming } from './freshness'
import type {
  AtomicDatasetOption,
  CaliberChange,
  CaliberReview,
  Compared,
  Definition,
  MetricDetail,
  MetricEntry,
  NewAtomic,
  NewComposite,
  Replay,
} from './metrics'
import type {
  AuditEntry,
  DataSourceDraft,
  DataSourceView,
  SourceStatus,
  SourceType,
  FileView,
  SheetOption,
  SyncRunView,
  TableMeta,
  TablePreview,
  TableSummary,
  TestResult,
  TypeView,
  Usage,
} from './datasource'
import type {
  Attrs,
  DatasetPermissionSummary,
  DatasetPermissions,
  DatasetPolicy,
  ExportSetting,
  GroupInput,
  PermissionExplanation,
  PermissionUser,
  PolicyRecord,
  PreviewRequest,
  Targets,
  UserGroup,
} from './permissions'
import type {
  CollectedValues,
  CreateRequest,
  DatasetSpec,
  DatasetSummary,
  DatasetView,
  FieldSpec,
  JoinCheck,
  JoinSpec,
  JoinSuggestion,
  Options,
  PublishResult,
  RelationAudit,
  SqlCheckResult,
  Validation,
} from './dataset'
import type { CalcCheck, GroupCount } from './calc'
import type {
  DashboardSpec,
  DashboardSummary,
  DashboardView,
  VersionSummary,
  VersionView,
  DataView,
  QuestionWidget,
  SemanticQuery,
  Visibility,
  Widget,
} from './dashboard'
import type {
  ChannelKey,
  InboxMessage,
  ItemKind,
  MessageKind,
  MonitorItemView,
  MonitorRun,
  MonitorSpec,
  Recipient,
  AlertSpec,
  Trial,
  Handling,
  Incident,
} from './monitor'
import type {
  Catalog,
  DemoUser,
  PlanEdits,
  QueryResult,
  SessionEvent,
  SessionHit,
  SessionInfo,
  SettlementCard,
} from './types'

/** An API error with the platform's stable error code. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly details: Record<string, unknown> = {},
    readonly operationId?: string,
  ) {
    super(message)
  }
}

const TOKEN_KEY = 'bi.token'

let onEnded: (() => void) | null = null

export const auth = {
  token: (): string | null => sessionStorage.getItem(TOKEN_KEY),
  set: (token: string) => {
    sessionStorage.setItem(TOKEN_KEY, token)
    setDiagnosticsCacheScope(token)
  },
  clear: () => {
    sessionStorage.removeItem(TOKEN_KEY)
    setDiagnosticsCacheScope(null)
  },
  /** Calls back when the server no longer accepts the session; returns how to stop listening. */
  whenEnded: (listener: () => void): (() => void) => {
    onEnded = listener
    return () => {
      if (onEnded === listener) onEnded = null
    }
  },
}

/** Ends the session its token no longer opens, unless a newer one has taken its place. */
function refused(token: string): void {
  if (token !== auth.token()) return
  auth.clear()
  onEnded?.()
}

/** Current signed-in user summary from {@code /api/v1/auth/me}. */
export interface AuthMe {
  userId: string
  displayName: string
  email: string | null
  tenant: string
  roles: string[]
  clearance: number
  /** `local` is a built-in account, `oidc` single sign-on, `jwt` a token issued elsewhere. */
  authMode: 'staffos' | 'local' | 'oidc' | 'jwt' | string
  mustChangePassword: boolean
}

/** What the sign-in page offers: built-in accounts, and the name of the single sign-on, if any. */
export interface SignInOptions {
  password: boolean
  sso: string | null
}

/** A new session, from signing in or from changing the password. */
export interface LoginResult {
  token: string
  userId: string
  displayName: string
  email: string | null
  roles: string[]
  clearance: number
  /** Whether nothing works until the temporary password is replaced. */
  mustChangePassword: boolean
}

export async function call<T>(path: string, init: RequestInit = {}): Promise<T> {
  return send<T>(path, init, auth.token())
}

/** Signing in must not depend on whatever token is still around. */
function anonymous<T>(path: string, body?: unknown): Promise<T> {
  return send<T>(path, body ? { method: 'POST', body: JSON.stringify(body) } : {}, null)
}

async function send<T>(path: string, init: RequestInit, token: string | null): Promise<T> {
  const headers = new Headers(init.headers)
  const method = (init.method ?? 'GET').toUpperCase()
  if (method !== 'GET' && method !== 'HEAD' && !headers.has('X-Requested-With')) {
    headers.set('X-Requested-With', 'fetch')
  }
  if (token) headers.set('Authorization', `Bearer ${token}`)
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type'))
    headers.set('Content-Type', 'application/json')
  const res = await fetch(apiUrl(path), { ...init, headers })
  if (!res.ok) {
    if (res.status === 401 && token) refused(token)
    if (res.status === 401 && !token && isPortalContext() && path !== '/api/v1/auth/me') {
      postSessionExpired('unauthorized')
    }
    const body = (await res.json().catch(() => ({}))) as {
      code?: string
      message?: string
      details?: Record<string, unknown>
    }
    throw new ApiError(
      res.status,
      body.code ?? 'HTTP_' + res.status,
      body.message ?? res.statusText,
      body.details ?? {},
      res.headers.get('X-Operation-Id') ?? undefined,
    )
  }
  if (res.status === 204) return undefined as T
  return (await res.json()) as T
}

const diagnosticPath = (id: string) => '/api/v1/diagnostics/operations/' + encodeURIComponent(id)

export function lookupDiagnostic(id: string, signal: AbortSignal) {
  return call<OperationSummary>(diagnosticPath(id), { signal, cache: 'no-store' })
}

// 回执不参与会话鉴权的状态变更，采集失败不重发提问，也不打断阅读。
export async function postReceipt(id: string, receipt: Receipt) {
  const headers = new Headers({ 'Content-Type': 'application/json', 'X-Requested-With': 'fetch' })
  const token = auth.token()
  if (token) headers.set('Authorization', 'Bearer ' + token)
  await fetch(apiUrl(diagnosticPath(id) + '/receipt'), {
    method: 'POST',
    headers,
    body: JSON.stringify(receipt),
    signal: AbortSignal.timeout(5000),
  })
}

const modelPath = '/api/v1/models'
export const api = {
  previewReuse: (
    source: { sessionId: string; seq: number },
    action: 'CREATE_ALERT' | 'ADD_WIDGET',
    candidate: AlertSpec | Widget,
  ) =>
    call<{ decision: string; reasons: string[]; previewId: string | null }>(
      '/api/v1/reuse/preview',
      {
        method: 'POST',
        body: JSON.stringify({
          source: { type: 'ANSWER', sessionId: source.sessionId, seq: source.seq },
          action,
          candidate,
        }),
      },
    ),
  releases: releaseApi(call),
  business: businessApi(call),
  questionFiles: questionFilesApi(call),
  reconciliation: reconciliationApi(call),
  evidence: {
    inspect: (id: string) =>
      call<import('./evidence').Basis>('/api/v1/evidence/' + encodeURIComponent(id)),
    recheck: (id: string) =>
      call<import('./evidence').Rechecked>(
        '/api/v1/evidence/' + encodeURIComponent(id) + '/recheck',
        { method: 'POST', body: JSON.stringify({ mode: 'ORIGINAL_DATES' }) },
      ),
  },
  accounts: accountsApi(call),
  hints: hintApi(call),
  learning: learningApi(call),
  ontology: ontologyApi(call),
  modeling: modelingApi(call),
  impact: {
    catalog: () => call<import('./impact').LineageEntry[]>('/api/v1/semantic/lineage/catalog'),
    trace: (target: import('./impact').LineageTarget) =>
      call<import('./impact').LineageResult>('/api/v1/semantic/lineage', {
        method: 'POST',
        body: JSON.stringify(target),
      }),
    preview: (target: import('./impact').ImpactTarget) =>
      call<import('./impact').ImpactPreview>('/api/v1/semantic/impact/preview', {
        method: 'POST',
        body: JSON.stringify(target),
      }),
    validate: (target: import('./impact').ImpactTarget, previewId: string, ids: string[]) =>
      call<import('./impact').ImpactResult[]>('/api/v1/semantic/impact/validate', {
        method: 'POST',
        body: JSON.stringify({ target, previewId, ids }),
      }),
  },
  intelligence: {
    discover: (q: string) =>
      call<import('./intelligence').Matches>(
        '/api/v1/semantic/discover?q=' + encodeURIComponent(q),
      ),
    graph: (key: string, depth: number) =>
      call<import('./intelligence').Neighborhood>(
        '/api/v1/semantic/metrics/' + encodeURIComponent(key) + '/graph?depth=' + depth,
      ),
    series: (data: import('./intelligence').SeriesRequest) =>
      call<import('./intelligence').SeriesResult>('/api/v1/analysis/series', {
        method: 'POST',
        body: JSON.stringify(data),
      }),
  },
  datasetChoice: {
    get: () => call<ChoiceView>('/api/v1/semantic/dataset-choice'),
  },
  automation: {
    get: () => call<AdmissionView>('/api/v1/automation/admissions'),
    change: (capability: Capability, body: AdmissionChange) =>
      call<AdmissionView>(`/api/v1/automation/admissions/${capability}`, {
        method: 'PUT',
        body: JSON.stringify(body),
      }),
    record: (draft: EvaluationDraft) =>
      call<AdmissionView>('/api/v1/automation/evaluations', {
        method: 'POST',
        body: JSON.stringify(draft),
      }),
  },
  holidays: {
    get: () => call<HolidayView>('/api/v1/holidays'),
    save: (year: number, days: string) =>
      call<HolidayView>(`/api/v1/holidays/${year}`, {
        method: 'PUT',
        body: JSON.stringify({ days }),
      }),
    remove: (year: number) => call<HolidayView>(`/api/v1/holidays/${year}`, { method: 'DELETE' }),
  },
  embedding: {
    get: () => call<EmbeddingView>(modelPath + '/embedding'),
    test: (revision: number, draft: EmbeddingDraft) =>
      call<EmbeddingProbe>(modelPath + '/embedding/test?revision=' + revision, {
        method: 'POST',
        body: JSON.stringify(draft),
      }),
    save: (revision: number, draft: EmbeddingDraft) =>
      call<EmbeddingView>(modelPath + '/embedding?revision=' + revision, {
        method: 'PUT',
        body: JSON.stringify(draft),
      }),
    reset: (revision: number) =>
      call<EmbeddingView>(modelPath + '/embedding?revision=' + revision, { method: 'DELETE' }),
  },
  models: {
    list: () => call<ModelOverview>(modelPath),
    options: () => call<ModelOptions>(modelPath + '/options'),
    save: (revision: number, id: string, draft: ModelDraft) =>
      call<ModelOverview>(
        modelPath + (id ? '/' + encodeURIComponent(id) : '') + '?revision=' + revision,
        { method: id ? 'PUT' : 'POST', body: JSON.stringify({ clearKey: false, ...draft }) },
      ),
    test: (id: string, draft: ModelDraft) =>
      call<{ elapsedMs: number }>(modelPath + '/test?id=' + encodeURIComponent(id), {
        method: 'POST',
        body: JSON.stringify({ clearKey: false, ...draft }),
      }),
    remove: (revision: number, id: string) =>
      call<ModelOverview>(modelPath + '/' + encodeURIComponent(id) + '?revision=' + revision, {
        method: 'DELETE',
      }),
    route: (revision: number, route: Routing) =>
      call<ModelOverview>(modelPath + '/routing?revision=' + revision, {
        method: 'PUT',
        body: JSON.stringify(route),
      }),
  },
  me: () => call<AuthMe>('/api/v1/auth/me'),
  login: async (username: string, password: string): Promise<LoginResult> => {
    const r = await anonymous<LoginResult>('/api/v1/auth/login', { username, password })
    auth.set(r.token)
    return r
  },
  /** Changes the own password; every other session of the account ends. */
  changePassword: async (currentPassword: string, newPassword: string): Promise<LoginResult> => {
    const r = await call<LoginResult>('/api/v1/auth/password', {
      method: 'POST',
      body: JSON.stringify({ currentPassword, newPassword }),
    })
    auth.set(r.token)
    return r
  },
  signInOptions: () => anonymous<SignInOptions>('/api/v1/auth/options'),
  sso: {
    start: (redirectUri: string) => anonymous<SsoStart>('/api/v1/auth/sso/start', { redirectUri }),
    finish: async (code: string, state: string, transaction: string): Promise<LoginResult> => {
      const r = await anonymous<LoginResult>('/api/v1/auth/sso/token', { code, state, transaction })
      auth.set(r.token)
      return r
    },
  },
  demoUsers: () => call<Record<string, DemoUser>>('/api/v1/dev/users'),
  signIn: async (user: string) => {
    const r = await call<{ token: string }>(`/api/v1/dev/token/${encodeURIComponent(user)}`, {
      method: 'POST',
    })
    auth.set(r.token)
  },
  catalog: () => call<Catalog>('/api/v1/semantic/catalog'),
  runSemQuery: (query: Record<string, unknown>) =>
    call<import('./types').QueryResult>('/api/v1/query', {
      method: 'POST',
      body: JSON.stringify(query),
    }),
  semanticWorkbench: () => call<import('./workbench').WorkbenchView>('/api/v1/semantic/workbench'),
  semanticAiDraft: (req: import('./workbench').AiDraftRequest) =>
    call<import('./workbench').AiDraftResponse>('/api/v1/semantic/ai-draft', {
      method: 'POST',
      body: JSON.stringify(req),
    }),
  logicalViews: {
    list: () => call<import('./workbench').LogicalView[]>('/api/v1/logical-views'),
    create: (req: import('./workbench').LogicalViewRequest) =>
      call<import('./workbench').LogicalView>('/api/v1/logical-views', {
        method: 'POST',
        body: JSON.stringify(req),
      }),
    remove: (key: string) =>
      call<unknown>('/api/v1/logical-views/' + encodeURIComponent(key), { method: 'DELETE' }).then(
        () => undefined,
      ),
  },
  semanticYaml: {
    exportYaml: (domain?: string, dataset?: string) => {
      const params = new URLSearchParams()
      if (domain) params.set('domain', domain)
      if (dataset) params.set('dataset', dataset)
      const qs = params.toString()
      return call<import('./workbench').YamlExportResponse>(
        '/api/v1/semantic/yaml/export' + (qs ? '?' + qs : ''),
      )
    },
    validate: (yaml: string) =>
      call<import('./workbench').YamlValidationResult>('/api/v1/semantic/yaml/validate', {
        method: 'POST',
        body: JSON.stringify({ yaml }),
      }),
    importYaml: (yaml: string) =>
      call<import('./workbench').YamlImportResponse>('/api/v1/semantic/yaml/import', {
        method: 'POST',
        body: JSON.stringify({ yaml }),
      }),
  },
  sessions: () => call<SessionInfo[]>('/api/v1/sessions'),
  searchSessions: (q: string) => call<SessionHit[]>(`/api/v1/sessions/search${query({ q })}`),
  /** An analysis report as a Markdown file, written for what the caller may see now. */
  downloadReport: async (
    sessionId: string,
    seq: number,
  ): Promise<{ blob: Blob; fileName: string }> => {
    const headers = new Headers()
    const token = auth.token()
    if (token) headers.set('Authorization', `Bearer ${token}`)
    const path = `/api/v1/sessions/${encodeURIComponent(sessionId)}/reports/${seq}/markdown`
    const res = await fetch(apiUrl(path), { headers })
    if (!res.ok) {
      if (res.status === 401 && token) refused(token)
      const err = (await res.json().catch(() => ({}))) as { code?: string; message?: string }
      throw new ApiError(res.status, err.code ?? 'HTTP_' + res.status, err.message ?? '下载失败')
    }
    return {
      blob: await res.blob(),
      fileName: fileNameOf(res.headers.get('Content-Disposition'), '分析报告.md'),
    }
  },
  newSession: (title: string) =>
    call<SessionInfo>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title }) }),
  updateSession: (sessionId: string, change: { title?: string; pinned?: boolean }) =>
    call<SessionInfo>(`/api/v1/sessions/${encodeURIComponent(sessionId)}`, {
      method: 'PATCH',
      body: JSON.stringify(change),
    }),
  deleteSession: (sessionId: string) =>
    call<undefined>(`/api/v1/sessions/${encodeURIComponent(sessionId)}`, { method: 'DELETE' }),
  send: (sessionId: string, text: string, opts: AskOptions = {}) =>
    call<{ accepted: boolean; settlementCards: number; operationId?: string }>(
      `/api/v1/sessions/${sessionId}/messages`,
      {
        method: 'POST',
        body: JSON.stringify({ ...messageBody(text, opts), businessCardsVersion: 1 }),
      },
    ),
  questions: {
    saved: () => call<SavedQuestion[]>('/api/v1/questions/saved'),
    save: (body: { question: string } | { sessionId: string; seq: number }) =>
      call<SavedQuestion>('/api/v1/questions/saved', {
        method: 'POST',
        body: JSON.stringify(body),
      }),
    remove: (id: string) =>
      call<undefined>(`/api/v1/questions/saved/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    rate: (
      sessionId: string,
      seq: number,
      body: { rating: 'up' | 'down'; reason?: string; comment?: string },
    ) =>
      call<AnswerFeedback>(`/api/v1/sessions/${sessionId}/answers/${seq}/feedback`, {
        method: 'PUT',
        body: JSON.stringify(body),
      }),
    feedback: (rating?: 'up' | 'down', days = 30) =>
      call<AnswerFeedback[]>(`/api/v1/questions/feedback${query({ rating, days: String(days) })}`),
    verified: () => call<VerifiedQuestion[]>('/api/v1/questions/verified'),
    previewVerified: (on: { sessionId: string; seq: number }, question: string) =>
      call<VerifiedTrial>(
        `/api/v1/questions/feedback/${encodeURIComponent(on.sessionId)}/${on.seq}/verified/preview`,
        { method: 'POST', body: JSON.stringify({ question }) },
      ),
    publishVerified: (on: { sessionId: string; seq: number }, body: PublishVerified) =>
      call<VerifiedQuestion[]>(
        `/api/v1/questions/feedback/${encodeURIComponent(on.sessionId)}/${on.seq}/verified`,
        { method: 'POST', body: JSON.stringify(body) },
      ),
    reviewVerified: (id: string) =>
      call<VerifiedTrial>(`/api/v1/questions/verified/${encodeURIComponent(id)}/review`, {
        method: 'POST',
      }),
    confirmVerified: (id: string, modelVersion: number) =>
      call<VerifiedQuestion>(`/api/v1/questions/verified/${encodeURIComponent(id)}/confirm`, {
        method: 'POST',
        body: JSON.stringify({ modelVersion }),
      }),
    disableVerified: (id: string) =>
      call<VerifiedQuestion>(`/api/v1/questions/verified/${encodeURIComponent(id)}/disable`, {
        method: 'POST',
      }),
  },
  stopPlan: (id: string) =>
    call<undefined>(`/api/v1/plans/${encodeURIComponent(id)}/stop`, { method: 'POST' }),
  planOptions: (id: string) =>
    call<{ selected: string[]; choices: { key: string; name: string }[] }>(
      `/api/v1/plans/${encodeURIComponent(id)}/options`,
    ),
  reanalyze: (id: string, dimensions?: string[]) =>
    call<{ planId: string; operationId?: string }>(
      `/api/v1/plans/${encodeURIComponent(id)}/reanalyze`,
      {
        method: 'POST',
        body: JSON.stringify({ dimensions }),
      },
    ),
  confirmPlan: (planId: string, edits: PlanEdits) =>
    call<{ accepted: boolean; operationId?: string }>(`/api/v1/plans/${planId}/confirm`, {
      method: 'POST',
      body: JSON.stringify(edits),
    }),
  cards: () => call<SettlementCard[]>('/api/v1/evolution/cards'),
  cardAction: (id: string, action: 'confirm' | 'activate' | 'reject' | 'rollback') =>
    call<SettlementCard>(`/api/v1/evolution/cards/${id}/${action}`, { method: 'POST' }),
  dataSources: dataSourceApi(),
  schedules: scheduleApi(),
  datasets: datasetApi(),
  freshness: freshnessApi(),
  quality: qualityApi(),
  metrics: metricApi(),
  dashboards: dashboardApi(),
  analysis: analysisApi(),
  monitor: monitorApi(),
  inbox: inboxApi(),
  permissions: permissionApi(),
  /** A stored result as a CSV file (the result id comes from a query or widget). */
  resultCsv: async (resultId: string): Promise<Blob> => {
    const headers = new Headers()
    const token = auth.token()
    if (token) headers.set('Authorization', `Bearer ${token}`)
    const res = await fetch(apiUrl(`/api/v1/results/${encodeURIComponent(resultId)}/csv`), {
      headers,
    })
    if (res.status === 401 && token) refused(token)
    if (!res.ok) throw new ApiError(res.status, 'HTTP_' + res.status, '导出失败')
    return res.blob()
  },
}

function query(params: Record<string, string | undefined>): string {
  const q = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) if (v) q.set(k, v)
  const s = q.toString()
  return s ? `?${s}` : ''
}

export type ReportPeriod = 'day' | 'week' | 'month'
export type ReportBasis = 'recipient' | 'owner'
export interface Schedule {
  id: string
  name: string
  cron: string
  next: string
  enabled: boolean
  owner: string
  recipients: string[]
  /** Where the report goes: email and the enterprise channels. */
  channels: ChannelKey[]
  /** Users who get their own report, or the enterprise messages about the creator's. */
  members: string[]
  /** Whose data permissions the numbers use. */
  basis: ReportBasis
  /** Addresses without an account that an administrator still has to approve. */
  unapproved: string[]
  canApprove: boolean
  variables: {
    metrics: string[]
    dimensions: string[]
    title: string
    template: string
    /** Absent for weekly reports. */
    period?: ReportPeriod
    /** Waits up to 4 hours for late data. */
    hold?: boolean
  }
}
export interface ReviewItem {
  id: string
  scheduleId: string
  title: string
  owner: string
  createdAt: string
  state: 'PENDING' | 'APPROVED' | 'REJECTED'
  issues: string[]
  body: string
  reviewer?: string
  note?: string
  decisionAt?: string
  canReview: boolean
  /** Whose own report it is; absent for the creator's. */
  recipient?: string | null
}
/** How one recipient fared in a run that computes a report per recipient. */
export interface RecipientRun {
  user: string
  state: 'PENDING' | 'RUNNING' | 'DELIVERED' | 'WITHHELD' | 'SKIPPED' | 'FAILED'
  detail: string
  reportId?: string | null
}
export interface ReportRun {
  firedAt: string
  status: string
  detail: string
  /** The full report everybody got, when one was delivered. */
  reportId?: string | null
  recipients?: RecipientRun[]
}
export interface ReportText {
  id: string
  title: string
  owner: string
  firedAt: string
  credibility: string
  body: string
}
export interface MailStatus {
  channel: string
  id: number
  state: string
  attempts: number
  createdAt: string
  sentAt?: string
  nextAt?: string
  error?: string
  /** Who gets the enterprise message; absent for e-mail. */
  recipient?: string | null
  reportId?: string | null
}

function scheduleApi() {
  const base = '/api/v1/schedules'
  const one = (id: string) => base + '/' + encodeURIComponent(id)
  return {
    list: () => call<Schedule[]>(base),
    reviews: () => call<ReviewItem[]>(base + '/reviews'),
    decide: (id: string, approve: boolean, note: string) =>
      call<{ state: string }>(base + '/reviews/' + encodeURIComponent(id), {
        method: 'POST',
        body: JSON.stringify({ approve, note }),
      }),
    options: () => call<{ push: boolean }>(base + '/options'),
    report: (id: string) => call<ReportText>(base + '/reports/' + encodeURIComponent(id)),
    create: (
      s: Pick<
        Schedule,
        'name' | 'cron' | 'variables' | 'recipients' | 'channels' | 'members' | 'basis'
      >,
    ) =>
      call<Schedule>(base, {
        method: 'POST',
        body: JSON.stringify({ ...s, zone: 'Asia/Shanghai', skill: 'weekly-business-report' }),
      }),
    run: (id: string) => call<ReportRun>(one(id) + '/run', { method: 'POST' }),
    perRecipient: (id: string) => call<Schedule>(one(id) + '/per-recipient', { method: 'POST' }),
    approve: (id: string) => call<Schedule>(one(id) + '/approve', { method: 'POST' }),
    enable: (id: string, enabled: boolean) =>
      call<undefined>(one(id) + '/enabled?enabled=' + String(enabled), { method: 'POST' }),
    remove: (id: string) => call<{ deleted: string }>(one(id), { method: 'DELETE' }),
    runs: (id: string) => call<ReportRun[]>(one(id) + '/deliveries'),
    mail: (id: string) => call<MailStatus[]>(one(id) + '/mail'),
    retry: (id: string, mailId: number) =>
      call<undefined>(one(id) + '/mail/' + String(mailId) + '/retry', { method: 'POST' }),
  }
}

function monitorApi() {
  const base = '/api/v1/monitor'
  const item = (id: string) => `${base}/items/${encodeURIComponent(id)}`
  const post = <T>(path: string, body?: unknown) =>
    call<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })
  return {
    capabilities: () =>
      call<{ canCreate: boolean; analyzeByDefault: boolean }>(`${base}/capabilities`),
    analyses: () => call<RatedAnalysis[]>(`${base}/analyses`),
    rate: (finding: string, rating: Rating) =>
      call<{ rating: Rating }>(`${base}/analyses/${encodeURIComponent(finding)}/rating`, {
        method: 'PUT',
        body: JSON.stringify({ rating }),
      }),
    recipients: () => call<Recipient[]>(`${base}/recipients`),
    list: (kind?: ItemKind) => call<MonitorItemView[]>(`${base}/items${query({ kind })}`),
    get: (id: string) => call<MonitorItemView>(item(id)),
    create: (name: string, spec: MonitorSpec, previewId?: string) =>
      call<MonitorItemView>(`${base}/${spec.type === 'alert' ? 'alerts' : 'subscriptions'}`, {
        method: 'POST',
        body: JSON.stringify({ name, spec }),
        headers: previewId ? { 'X-BI-Reuse-Preview': previewId } : undefined,
      }),
    update: (id: string, version: number, name: string, spec: MonitorSpec) =>
      call<MonitorItemView>(`${item(id)}?version=${version}`, {
        method: 'PUT',
        body: JSON.stringify({ name, spec }),
      }),
    remove: (id: string) => call<undefined>(item(id), { method: 'DELETE' }),
    setEnabled: (id: string, enabled: boolean) =>
      call<MonitorItemView>(`${item(id)}/enabled`, {
        method: 'PUT',
        body: JSON.stringify({ enabled }),
      }),
    run: (id: string) => post<MonitorRun>(`${item(id)}/run`),
    mail: (id: string) => call<MailStatus[]>(item(id) + '/mail'),
    retry: (id: string, mailId: number) =>
      post<undefined>(item(id) + '/mail/' + String(mailId) + '/retry'),
    runs: (id: string) => call<MonitorRun[]>(`${item(id)}/runs`),
    tryAlert: (spec: AlertSpec, previewId?: string) =>
      call<Trial>(`${base}/alerts/try`, {
        method: 'POST',
        body: JSON.stringify(spec),
        headers: previewId ? { 'X-BI-Reuse-Preview': previewId } : undefined,
      }),
    incidents: () => call<Incident[]>(`${base}/incidents`),
    handleIncident: (id: string, handling: Handling, note: string | null) =>
      call<undefined>(`${base}/incidents/${encodeURIComponent(id)}`, {
        method: 'PUT',
        body: JSON.stringify({ handling, note }),
      }),
  }
}

function permissionApi() {
  const base = '/api/v1/permissions'
  const put = <T>(path: string, body: unknown) =>
    call<T>(path, { method: 'PUT', body: JSON.stringify(body) })
  const post = <T>(path: string, body: unknown) =>
    call<T>(path, { method: 'POST', body: JSON.stringify(body) })
  return {
    capabilities: () =>
      call<{ canManage: boolean; canExport: boolean; canTrace: boolean }>(`${base}/capabilities`),
    datasets: () => call<DatasetPermissionSummary[]>(`${base}/datasets`),
    dataset: (key: string) =>
      call<DatasetPermissions>(`${base}/datasets/${encodeURIComponent(key)}`),
    saveDataset: (key: string, version: number, policy: DatasetPolicy) =>
      put<PolicyRecord>(`${base}/datasets/${encodeURIComponent(key)}?version=${version}`, policy),
    exportAccess: () => call<ExportSetting>(`${base}/export`),
    saveExportAccess: (version: number, restricted: boolean, allowed: Targets) =>
      put<ExportSetting>(`${base}/export?version=${version}`, { restricted, allowed }),
    groupOptions: () => call<import('./permissions').GroupOption[]>(base + '/requests/options'),
    requests: (review: boolean) =>
      call<import('./permissions').AccessRequest[]>(base + '/requests?review=' + String(review)),
    apply: (groupId: string, reason: string, days: number | null) =>
      post<undefined>(base + '/requests', { groupId, reason, days }),
    revokeTemporary: (groupId: string, userId: string) =>
      call<undefined>(
        `${base}/groups/${encodeURIComponent(groupId)}/temporary/${encodeURIComponent(userId)}`,
        { method: 'DELETE' },
      ),
    decide: (id: string, approve: boolean) =>
      post<undefined>(
        base + '/requests/' + encodeURIComponent(id) + '?approve=' + String(approve),
        {},
      ),
    groups: () => call<UserGroup[]>(`${base}/groups`),
    createGroup: (g: GroupInput) => post<UserGroup>(`${base}/groups`, g),
    updateGroup: (id: string, version: number, g: GroupInput) =>
      put<UserGroup>(`${base}/groups/${encodeURIComponent(id)}?version=${version}`, g),
    removeGroup: (id: string) =>
      call<UserGroup>(`${base}/groups/${encodeURIComponent(id)}`, { method: 'DELETE' }),
    users: () => call<PermissionUser[]>(`${base}/users`),
    saveGrant: (user: string, attrs: Attrs, clearance: number | null) =>
      put<PermissionUser>(`${base}/users/${encodeURIComponent(user)}/grant`, { attrs, clearance }),
    explain: (user: string, dataset: string) =>
      call<PermissionExplanation>(`${base}/explain${query({ user, dataset })}`),
    previewQuery: (r: PreviewRequest) => post<QueryResult>(`${base}/preview/query`, r),
    previewRows: (r: PreviewRequest) => post<TablePreview>(`${base}/preview/rows`, r),
  }
}

function inboxApi() {
  const base = '/api/v1/inbox'
  return {
    list: (kind?: MessageKind, unreadOnly = false) =>
      call<InboxMessage[]>(base + query({ kind, unreadOnly: unreadOnly ? 'true' : undefined })),
    unread: () => call<{ count: number }>(`${base}/unread`),
    read: (id: string) =>
      call<undefined>(`${base}/${encodeURIComponent(id)}/read`, { method: 'POST' }),
    readAll: () => call<{ marked: number }>(`${base}/read-all`, { method: 'POST' }),
  }
}

function dataSourceApi() {
  const base = '/api/v1/datasources'
  const one = (key: string) => `${base}/${encodeURIComponent(key)}`
  return {
    pull: (key: string, version: number, full = false) =>
      call<DataSourceView>(`${one(key)}/snapshot?version=${version}&full=${full}`, {
        method: 'POST',
      }),
    types: () => call<TypeView[]>(`${base}/types`),
    list: (filter: { q?: string; type?: SourceType | ''; status?: SourceStatus | '' } = {}) =>
      call<DataSourceView[]>(
        base +
          query({
            q: filter.q,
            type: filter.type || undefined,
            status: filter.status || undefined,
          }),
      ),
    get: (key: string) => call<DataSourceView>(one(key)),
    testDraft: (draft: DataSourceDraft, editing?: string) =>
      call<TestResult>(`${base}/test${query({ key: editing })}`, {
        method: 'POST',
        body: JSON.stringify(draft),
      }),
    sheets: (file: File) => {
      const body = new FormData()
      body.set('file', file)
      return call<SheetOption[]>(`${base}/upload/sheets`, { method: 'POST', body })
    },
    file: (key: string) => call<FileView>(one(key) + '/file'),
    restoreFile: (key: string, version: number, revision: number) =>
      call<{ rows: number }>(`${one(key)}/file/restore?version=${version}&revision=${revision}`, {
        method: 'POST',
      }),
    updateFile: (key: string, body: FormData) =>
      call<{ rows: number }>(one(key) + '/file', { method: 'POST', body }),
    upload: (body: FormData) => call<DataSourceView>(`${base}/upload`, { method: 'POST', body }),
    create: (draft: DataSourceDraft) =>
      call<DataSourceView>(base, { method: 'POST', body: JSON.stringify(draft) }),
    update: (key: string, version: number, draft: DataSourceDraft) =>
      call<DataSourceView>(`${one(key)}?version=${version}`, {
        method: 'PUT',
        body: JSON.stringify(draft),
      }),
    remove: (key: string) => call<undefined>(one(key), { method: 'DELETE' }),
    test: (key: string) => call<TestResult>(`${one(key)}/test`, { method: 'POST' }),
    sync: (key: string) => call<SyncRunView>(`${one(key)}/sync`, { method: 'POST' }),
    syncRun: (key: string) => call<SyncRunView>(`${one(key)}/sync`),
    tables: (key: string, q?: string) => call<TableSummary[]>(`${one(key)}/tables${query({ q })}`),
    columns: (key: string, q: string, dataType: string, offset: number, signal: AbortSignal) =>
      call<import('./datasource').ColumnSearch>(
        `${one(key)}/columns${query({ q, dataType, offset: String(offset) })}`,
        { signal },
      ),
    table: (key: string, schema: string, name: string) =>
      call<TableMeta>(`${one(key)}/table${query({ schema, name })}`),
    preview: (key: string, schema: string, name: string) =>
      call<TablePreview>(`${one(key)}/preview${query({ schema, name })}`),
    usage: (key: string) => call<Usage[]>(`${one(key)}/usage`),
    activity: (key: string, limit?: number) =>
      call<AuditEntry[]>(`${one(key)}/activity${query({ limit: limit?.toString() })}`),
    syncSchedule: (key: string) => call<SyncScheduleView>(`${one(key)}/sync-schedule`),
    saveSyncSchedule: (key: string, timing: SyncTiming) =>
      call<SyncScheduleView>(`${one(key)}/sync-schedule`, {
        method: 'PUT',
        body: JSON.stringify(timing),
      }),
  }
}

function metricApi() {
  const base = '/api/v1/metrics'
  const one = (key: string) => `${base}/${encodeURIComponent(key)}`
  const change = (key: string, version: number) => `${one(key)}/changes/${version}`
  const post = <T>(path: string, body?: unknown) =>
    call<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })
  return {
    reviewers: () => call<import('./metrics').Steward[]>(base + '/reviewers'),
    manage: (
      key: string,
      body: {
        owner: string
        offline: boolean
        expectedOwner: string
        expectedOffline: boolean
        reason: string
      },
    ) => post<MetricDetail>(one(key) + '/manage', body),
    progress: (key: string, v: number) =>
      call<import('./metrics').ReviewProgress | undefined>(change(key, v) + '/progress'),
    compare: (key: string, left: number, right: number) =>
      call<Replay>(one(key) + '/compare?left=' + left + '&right=' + right),
    list: () => call<MetricEntry[]>(base),
    reviews: () => call<CaliberReview[]>(`${base}/reviews`),
    get: (key: string) => call<MetricDetail>(one(key)),
    trend: (key: string) => call<Compared[]>(`${one(key)}/trend`),
    createChange: (key: string, definition: Definition, reason: string) =>
      post<CaliberChange>(`${one(key)}/changes`, { definition, reason }),
    saveChange: (key: string, version: number, definition: Definition, reason: string) =>
      call<CaliberChange>(change(key, version), {
        method: 'PUT',
        body: JSON.stringify({ definition, reason }),
      }),
    removeChange: (key: string, version: number) =>
      call<undefined>(change(key, version), { method: 'DELETE' }),
    replay: (key: string, version: number, dimension?: string) =>
      post<Replay>(`${change(key, version)}/replay`, { dimension: dimension || null }),
    submit: (
      key: string,
      version: number,
      dimension?: string,
      policy?: import('./metrics').MetricPolicy,
    ) =>
      post<CaliberChange>(`${change(key, version)}/submit`, {
        ...(policy ? { policy } : {}),
        dimension: dimension || null,
      }),
    withdraw: (key: string, version: number) =>
      post<CaliberChange>(`${change(key, version)}/withdraw`),
    approve: (key: string, version: number, comment?: string) =>
      post<CaliberChange>(`${change(key, version)}/approve`, { comment: comment || null }),
    reject: (key: string, version: number, comment: string) =>
      post<CaliberChange>(`${change(key, version)}/reject`, { comment }),
    rollback: (key: string, reason: string) => post<unknown>(`${one(key)}/rollback`, { reason }),
    createComposite: (
      metric: NewComposite,
      dimension?: string,
      policy?: import('./metrics').MetricPolicy,
    ) =>
      post<CaliberChange>(`${base}/composites`, {
        metric,
        ...(policy ? { policy } : {}),
        dimension: dimension || null,
      }),
    previewComposite: (metric: NewComposite, dimension?: string) =>
      post<Replay>(`${base}/composites/preview`, { metric, dimension: dimension || null }),
    atomicOptions: () => call<AtomicDatasetOption[]>(`${base}/atomics/options`),
    createAtomic: (
      metric: NewAtomic,
      dimension?: string,
      policy?: import('./metrics').MetricPolicy,
    ) =>
      post<CaliberChange>(`${base}/atomics`, {
        metric,
        ...(policy ? { policy } : {}),
        dimension: dimension || null,
      }),
    previewAtomic: (metric: NewAtomic, dimension?: string) =>
      post<Replay>(`${base}/atomics/preview`, { metric, dimension: dimension || null }),
    checkDuplicates: (req: import('./workbench').DuplicateCheckRequest) =>
      post<import('./workbench').DuplicateMatch[]>(`${base}/check-duplicates`, req),
  }
}

function freshnessApi() {
  const base = '/api/v1/freshness/datasets'
  const one = (key: string) => `${base}/${encodeURIComponent(key)}`
  return {
    list: () => call<DatasetFreshness[]>(base),
    get: (key: string) => call<DatasetFreshness>(one(key)),
    impact: (key: string) => call<DelayImpact>(`${one(key)}/impact`),
    check: (key: string) => call<DatasetFreshness>(`${one(key)}/check`, { method: 'POST' }),
    updated: (key: string) => call<DatasetFreshness>(`${one(key)}/updated`, { method: 'POST' }),
  }
}

function qualityApi() {
  const base = '/api/v1/quality/datasets'
  const one = (key: string) => `${base}/${encodeURIComponent(key)}`
  return {
    list: () => call<QualitySummary[]>(base),
    policy: (key: string) => call<import('./quality').QualityPolicy>(one(key) + '/policy'),
    savePolicy: (key: string, policy: import('./quality').QualityPolicy) =>
      call<import('./quality').QualityPolicy>(one(key) + '/policy', {
        method: 'PUT',
        body: JSON.stringify({
          expectedRev: policy.rev,
          mode: policy.mode,
          severityByRule: policy.severityByRule,
        }),
      }),
    get: (key: string) => call<DatasetQuality>(one(key)),
    save: (key: string, rule: QualityRule) =>
      call<DatasetQuality>(one(key), { method: 'PUT', body: JSON.stringify(rule) }),
    check: (key: string) => call<DatasetQuality>(`${one(key)}/check`, { method: 'POST' }),
  }
}

function datasetApi() {
  const base = '/api/v1/datasets'
  const one = (key: string) => `${base}/${encodeURIComponent(key)}`
  const post = <T>(path: string, body?: unknown) =>
    call<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })
  return {
    list: () => call<DatasetSummary[]>(base),
    options: () => call<Options>(`${base}/options`),
    checkSql: (dataSource: string, sql: string) =>
      post<SqlCheckResult>(`${base}/sql/check`, { dataSource, sql }),
    create: (request: CreateRequest) => post<DatasetView>(base, request),
    get: (key: string) => call<DatasetView>(one(key)),
    save: (key: string, version: number, draft: DatasetSpec) =>
      call<DatasetView>(`${one(key)}?version=${version}`, {
        method: 'PUT',
        body: JSON.stringify(draft),
      }),
    remove: (key: string) => call<undefined>(one(key), { method: 'DELETE' }),
    discover: (key: string, version: number, draft: DatasetSpec) =>
      post<import('./modelAdvice').Advice>(
        one(key) + '/model-suggestions?version=' + version,
        draft,
      ),
    adopt: (
      key: string,
      version: number,
      draft: DatasetSpec,
      signature: string,
      choices: string[],
    ) =>
      post<DatasetSpec>(one(key) + '/model-suggestions/apply', {
        version,
        draft,
        signature,
        choices,
      }),
    extractRules: (key: string, sql?: string, sourceReference?: string) =>
      post<import('./modelAdvice').RuleSuggestionResponse>(one(key) + '/rule-suggestions', {
        sql,
        sourceReference,
      }),
    adoptRules: (
      key: string,
      draft: DatasetSpec,
      sql: string,
      sourceReference: string,
      selected: import('./modelAdvice').RuleSelection,
    ) =>
      post<import('./modelAdvice').AdoptRulesResponse>(one(key) + '/rule-suggestions/adopt', {
        draft,
        sql,
        sourceReference,
        selectedCaseAliases: selected.cases,
        selectedJoins: selected.joins,
        selectedMetrics: selected.metrics,
        selectedFilters: selected.filters,
        filterMetrics: selected.filterMetrics,
      }),
    checkRuleDrift: (key: string, sql?: string) =>
      sql
        ? post<import('./modelAdvice').RuleDriftReport>(one(key) + '/rule-drift', { sql })
        : call<import('./modelAdvice').RuleDriftReport>(one(key) + '/rule-drift'),
    refreshValueProfiles: (key: string) =>
      post<import('./modelAdvice').FieldValueProfile[]>(one(key) + '/value-profiles/refresh'),
    listValueProfiles: (key: string) =>
      call<import('./modelAdvice').FieldValueProfile[]>(one(key) + '/value-profiles'),
    suggestJoin: (key: string, draft: DatasetSpec, table: string) =>
      post<JoinSuggestion>(`${one(key)}/joins/suggest${query({ table })}`, draft),
    checkJoin: (key: string, draft: DatasetSpec, join: JoinSpec) =>
      post<JoinCheck>(`${one(key)}/joins/check`, { draft, join }),
    collectValues: (key: string, draft: DatasetSpec, field: string) =>
      post<CollectedValues>(`${one(key)}/fields/${encodeURIComponent(field)}/values`, draft),
    checkCalc: (key: string, draft: DatasetSpec, field: FieldSpec) =>
      post<CalcCheck>(`${one(key)}/calc/check`, { draft, field }),
    previewGroups: (key: string, draft: DatasetSpec, field: FieldSpec) =>
      post<GroupCount[]>(`${one(key)}/calc/groups`, { draft, field }),
    preview: (key: string, draft: DatasetSpec) => post<TablePreview>(`${one(key)}/preview`, draft),
    trial: (key: string, draft: DatasetSpec, metric: string) =>
      post<QueryResult>(`${one(key)}/metrics/${encodeURIComponent(metric)}/trial`, draft),
    validate: (key: string, draft?: DatasetSpec) => post<Validation>(`${one(key)}/validate`, draft),
    validateFull: (key: string, version: number) =>
      post<Validation>(`${one(key)}/validate?version=${version}&full=true`),
    auditPublished: (key: string, version: number) =>
      post<RelationAudit[]>(`${one(key)}/relation-audit?version=${version}`),
    publish: (key: string, version: number, full = false) =>
      post<PublishResult>(`${one(key)}/publish?version=${version}${full ? '&full=true' : ''}`),
    activity: (key: string) => call<AuditEntry[]>(`${one(key)}/activity`),
  }
}

/** 仅事件流可以自动重连。提交类请求由用户确认重试，不能在后台重放。 */
function streamRetryMs(header: string | null, fallback: number): number {
  if (!header) return fallback
  const ms = /^\d+$/.test(header) ? Number(header) * 1000 : Date.parse(header) - Date.now()
  return Number.isFinite(ms) && ms > 0 ? Math.min(2147483647, Math.max(1000, ms)) : fallback
}

/**
 * Follows a session's events. Reconnects after a dropped connection and resumes after the last
 * event received (Last-Event-ID), so no event is lost or shown twice.
 */
export function followSession(
  sessionId: string,
  onEvent: (e: SessionEvent) => void,
  onDisconnect?: () => void,
  onLimited?: (waiting: boolean) => void,
): { close: () => void } {
  let closed = false
  let lastSeq = 0
  let limited = false
  let backoff = 2000
  let resume: (() => void) | undefined
  let controller: AbortController | null = null

  const connect = async (): Promise<void> => {
    while (!closed) {
      let delay = 1000
      controller = new AbortController()
      try {
        const headers: Record<string, string> = { Accept: 'text/event-stream' }
        const token = auth.token()
        if (token) headers.Authorization = `Bearer ${token}`
        if (lastSeq > 0) headers['Last-Event-ID'] = String(lastSeq)
        const res = await fetch(apiUrl(`/api/v1/sessions/${sessionId}/events`), {
          headers,
          signal: controller.signal,
        })
        if (closed) return
        if (res.status === 401 && token) refused(token)
        if (res.status === 429) {
          delay = streamRetryMs(res.headers.get('Retry-After'), backoff)
          backoff = Math.min(30000, backoff * 2)
          if (!limited) onLimited?.(true)
          limited = true
          void res.body?.cancel().catch(() => {})
        }
        if (!res.ok || !res.body) throw new ApiError(res.status, 'STREAM', 'stream failed')
        if (limited) onLimited?.(false)
        limited = false
        backoff = 2000
        const reader = res.body.pipeThrough(new TextDecoderStream()).getReader()
        const parser = new SseParser()
        for (;;) {
          const { value, done } = await reader.read()
          if (closed) return
          if (done) break
          for (const m of parser.push(value)) {
            const event = JSON.parse(m.data) as SessionEvent
            if (event.seq > lastSeq + 1) {
              void reader.cancel().catch(() => {})
              throw new Error('会话事件缺失，等待补读')
            }
            if (event.seq > lastSeq) {
              lastSeq = event.seq
              onEvent(event)
            }
          }
        }
      } catch (e) {
        if (closed) return
        if (e instanceof ApiError && (e.status === 401 || e.status === 403)) return
      }
      if (!closed) {
        onDisconnect?.()
        await new Promise<void>((resolve) => {
          const timer = setTimeout(resolve, delay)
          resume = () => {
            clearTimeout(timer)
            resolve()
          }
        })
        resume = undefined
      }
    }
  }
  void connect()
  return {
    close: () => {
      closed = true
      controller?.abort()
      resume?.()
    },
  }
}

function dashboardApi() {
  const base = '/api/v1/dashboards'
  const one = (id: string) => `${base}/${encodeURIComponent(id)}`
  const post = <T>(path: string, body?: unknown) =>
    call<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) })
  return {
    list: () => call<DashboardSummary[]>(base),
    capabilities: () => call<{ canCreate: boolean }>(`${base}/capabilities`),
    create: (title: string, description = '') => post<DashboardView>(base, { title, description }),
    get: (id: string) => call<DashboardView>(one(id)),
    save: (id: string, version: number, draft: DashboardSpec) =>
      call<DashboardView>(`${one(id)}?version=${version}`, {
        method: 'PUT',
        body: JSON.stringify(draft),
      }),
    remove: (id: string) => call<undefined>(one(id), { method: 'DELETE' }),
    publish: (id: string, version: number) =>
      post<DashboardView>(`${one(id)}/publish?version=${version}`),
    setVisibility: (id: string, visibility: Visibility) =>
      call<DashboardView>(`${one(id)}/visibility`, {
        method: 'PUT',
        body: JSON.stringify({ visibility }),
      }),
    addWidget: (id: string, widget: Widget, previewId?: string) =>
      call<DashboardView>(`${one(id)}/widgets`, {
        method: 'POST',
        body: JSON.stringify(widget),
        headers: previewId ? { 'X-BI-Reuse-Preview': previewId } : undefined,
      }),
    data: (id: string, widget: string, state: Record<string, unknown>, batch?: string) =>
      call<DataView>(`${one(id)}/widgets/${encodeURIComponent(widget)}/data`, {
        method: 'POST',
        body: JSON.stringify(state),
        headers: batch ? { 'X-BI-Load': batch } : undefined,
      }),
    versions: (id: string) => call<VersionSummary[]>(`${one(id)}/versions`),
    version: (id: string, number: number) => call<VersionView>(`${one(id)}/versions/${number}`),
    versionData: (id: string, number: number, widget: string, state: Record<string, unknown>) =>
      post<DataView>(
        `${one(id)}/versions/${number}/widgets/${encodeURIComponent(widget)}/data`,
        state,
      ),
    /** Copies a published version into the draft; `version` is the dashboard's lock version. */
    restore: (id: string, number: number, version: number) =>
      post<DashboardView>(`${one(id)}/versions/${number}/restore?version=${version}`),
    filterValues: (id: string, dimension: string) =>
      call<string[]>(`${one(id)}/filters/${encodeURIComponent(dimension)}/values`),
    preview: (widget: Widget) => post<DataView>(`${base}/widgets/preview`, widget),
    fromQuestion: (question: string) =>
      post<QuestionWidget>(`${base}/widgets/from-question`, { question }),
    /** The whole dashboard as an Excel workbook with the given filters and drill-downs. */
    exportXlsx: async (
      id: string,
      body: Record<string, unknown>,
    ): Promise<{ blob: Blob; fileName: string }> => {
      const headers = new Headers({ 'Content-Type': 'application/json' })
      const token = auth.token()
      if (token) headers.set('Authorization', `Bearer ${token}`)
      const res = await fetch(apiUrl(`${one(id)}/export`), {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
      })
      if (!res.ok) {
        if (res.status === 401 && token) refused(token)
        const err = (await res.json().catch(() => ({}))) as { code?: string; message?: string }
        throw new ApiError(res.status, err.code ?? 'HTTP_' + res.status, err.message ?? '导出失败')
      }
      return {
        blob: await res.blob(),
        fileName: fileNameOf(res.headers.get('Content-Disposition'), '看板.xlsx'),
      }
    },
  }
}

function analysisApi() {
  const one = (id: string) => `/api/v1/analyses/${encodeURIComponent(id)}`
  return {
    fields: () => call<FieldPanel>('/api/v1/analysis/fields'),
    run: (layout: AnalysisLayout) =>
      call<AnalysisRun>('/api/v1/analysis/run', { method: 'POST', body: JSON.stringify(layout) }),
    fromQuery: (q: SemanticQuery) =>
      call<{ layout: AnalysisLayout; dropped: string[] }>('/api/v1/analysis/from-query', {
        method: 'POST',
        body: JSON.stringify(q),
      }),
    values: (dimension: string) =>
      call<string[]>(`/api/v1/analysis/dimensions/${encodeURIComponent(dimension)}/values`),
    list: (scope: 'mine' | 'shared') =>
      call<AnalysisSummary[]>(`/api/v1/analyses${query({ scope })}`),
    get: (id: string) => call<OpenedAnalysis>(one(id)),
    create: (body: SaveAnalysis) =>
      call<OpenedAnalysis>('/api/v1/analyses', { method: 'POST', body: JSON.stringify(body) }),
    update: (id: string, body: SaveAnalysis) =>
      call<OpenedAnalysis>(one(id), { method: 'PUT', body: JSON.stringify(body) }),
    share: (id: string, shared: boolean) =>
      call<OpenedAnalysis>(`${one(id)}/sharing`, {
        method: 'PUT',
        body: JSON.stringify({ shared }),
      }),
    remove: (id: string) => call<undefined>(one(id), { method: 'DELETE' }),
    /** The result as an Excel or CSV file, with column labels and the total row. */
    export: async (
      layout: AnalysisLayout,
      format: 'xlsx' | 'csv',
      title: string,
    ): Promise<{ blob: Blob; fileName: string }> => {
      const headers = new Headers({ 'Content-Type': 'application/json' })
      const token = auth.token()
      if (token) headers.set('Authorization', `Bearer ${token}`)
      const res = await fetch(apiUrl(`/api/v1/analysis/export${query({ format, title })}`), {
        method: 'POST',
        headers,
        body: JSON.stringify(layout),
      })
      if (!res.ok) {
        if (res.status === 401 && token) refused(token)
        const err = (await res.json().catch(() => ({}))) as { code?: string; message?: string }
        throw new ApiError(res.status, err.code ?? 'HTTP_' + res.status, err.message ?? '导出失败')
      }
      return {
        blob: await res.blob(),
        fileName: fileNameOf(res.headers.get('Content-Disposition'), `${title}.${format}`),
      }
    },
  }
}
