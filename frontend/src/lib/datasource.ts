/** Data source types, form handling and labels shared by the data source pages. */

export type SourceType =
  | 'MYSQL'
  | 'POSTGRESQL'
  | 'SQLSERVER'
  | 'ORACLE'
  | 'STARROCKS'
  | 'DORIS'
  | 'CLICKHOUSE'
  | 'HIVE'
  | 'MAXCOMPUTE'
  | 'FILE'
  | 'API'
  | 'H2'

export type SslMode = 'DISABLED' | 'PREFERRED' | 'REQUIRED'
export type SourceStatus = 'UNTESTED' | 'OK' | 'FAILED'

export interface TypeView {
  type: SourceType
  label: string
  group: string
  groupLabel: string
  defaultPort: number
  available: boolean
  /** The platform connects to it and queries it live; other types only import snapshots. */
  direct: boolean
  versions: string
  needsHost: boolean
  supportsSchema: boolean
  defaultSchema?: string | null
  /** Transport security to choose from, the default first. */
  sslModes: SslMode[]
  params: string[]
  snapshots?: { key: string; name: string }[]
  grantExample: string
}

export interface ConnectionSettings {
  host?: string | null
  port?: number | null
  database?: string | null
  schema?: string | null
  username?: string | null
  sslMode?: SslMode | null
  connectTimeoutSeconds?: number | null
  maxPoolSize?: number | null
  params: Record<string, string>
}

export interface TestResult {
  ok: boolean
  kind?: string | null
  title: string
  hint: string
  detail: string
  product: string
  version: string
  latencyMs: number
  testedAt: string
}

export interface SyncSummary {
  at: string
  tables: number
  columns: number
  added: number
  removed: number
  changed: number
  truncated: boolean
  millis: number
  /** When a sync last found a difference. */
  changedAt?: string | null
  /** What that sync found; lists leave it empty. */
  changes?: TableChange[]
}

export type ChangeKind = 'ADDED' | 'REMOVED' | 'CHANGED'

export interface TableChange {
  table: string
  kind: ChangeKind
  columns: { name: string; kind: ChangeKind; from?: string | null; to?: string | null }[]
}

/** The latest metadata sync, running or finished. */
export interface SyncRunView {
  state: 'IDLE' | 'RUNNING' | 'OK' | 'FAILED'
  automatic: boolean
  startedBy?: string | null
  startedAt?: string | null
  finishedAt?: string | null
  message?: string | null
  /** Published datasets whose tables or columns are gone or have another type. */
  affected: { dataset: string; name: string; problems: string[] }[]
}

export interface SheetOption {
  name: string
  rows: number
}

/** An uploaded file source's current file and the earlier contents it can go back to. */
export interface FileView {
  sheet?: string | null
  fileName?: string | null
  versions: {
    revision: number
    fileName?: string | null
    rows: number
    savedBy: string
    savedAt: string
  }[]
}

/** Schedule and latest result of an external snapshot's refresh. */
export interface SnapshotRefreshView {
  /** 0 when only refreshed by hand. */
  everySeconds: number
  nextAt?: string | null
  lastAt?: string | null
  ok: boolean
  automatic: boolean
  message?: string | null
  failures: number
  lastSuccessAt?: string | null
  /** Only for snapshots that merge changes instead of being replaced. */
  merge?: {
    rows: number
    changed: number
    fullAt: string
    nextFullAt: string
    /** Rows the last full check had to fix. */
    corrected: number
  } | null
}

export interface DataSourceView {
  key: string
  name: string
  description?: string | null
  type: SourceType
  connector?: SourceType | null
  typeLabel: string
  builtIn: boolean
  address: string
  settings: ConnectionSettings
  hasPassword: boolean
  status: SourceStatus
  syncState: SyncRunView['state']
  lastTest?: TestResult | null
  lastSync?: SyncSummary | null
  refresh?: SnapshotRefreshView | null
  usageCount: number
  createdBy: string
  createdAt: string
  updatedBy: string
  updatedAt: string
  version: number
}

export interface DataSourceDraft {
  key?: string
  name: string
  description?: string
  type: SourceType
  settings: ConnectionSettings
  password?: string
}

export interface TableSummary {
  schema: string
  name: string
  type: 'TABLE' | 'VIEW'
  remarks?: string | null
  columnCount: number
}

export interface Column {
  name: string
  dataType: string
  nullable: boolean
  primaryKey: boolean
  remarks?: string | null
}

export interface ColumnSearch {
  hits: { schema: string; table: string; column: Column }[]
  total: number
  dataTypes: string[]
}

export interface TableMeta {
  schema: string
  name: string
  type: 'TABLE' | 'VIEW'
  remarks?: string | null
  columns: Column[]
}

export interface TablePreview {
  columns: string[]
  rows: unknown[][]
  masked: string[]
}

export interface Usage {
  kind: string
  key: string
  name: string
}

export interface AuditEntry {
  at: string
  user: string
  action: string
  target: string
  outcome: string
  millis: number
}

/** What the create and edit forms hold; numbers stay text until submitted. */
export interface FormState {
  key: string
  name: string
  description: string
  host: string
  port: string
  database: string
  schema: string
  username: string
  password: string
  sslMode: SslMode
  connectTimeoutSeconds: string
  maxPoolSize: string
  params: string
}

export type FormErrors = Partial<Record<keyof FormState, string>>

const KEY = /^[a-z][a-z0-9_]{1,39}$/
const NAME = /^[A-Za-z0-9_$-]{1,64}$/
/** Oracle service names usually carry a domain. */
const SERVICE = /^[A-Za-z0-9_$]([A-Za-z0-9_$.-]{0,126}[A-Za-z0-9_$])?$/

export const STATUS_LABEL: Record<SourceStatus, string> = {
  OK: '可用',
  FAILED: '连接失败',
  UNTESTED: '未测试',
}

export const SSL_LABEL: Record<SslMode, string> = {
  DISABLED: '不使用 SSL',
  PREFERRED: '优先使用 SSL',
  REQUIRED: '必须使用 SSL',
}

const ACTION_LABEL: Record<string, string> = {
  'datasource.create': '新建',
  'datasource.update': '修改',
  'datasource.file-update': '更新文件',
  'datasource.file-restore': '恢复历史文件',
  'datasource.upload': '导入文件',
  'datasource.delete': '删除',
  'datasource.test': '测试连接',
  'datasource.test-draft': '测试连接（表单）',
  'datasource.sync': '同步元数据',
  'datasource.sync-schedule.update': '修改定时同步',
  'datasource.snapshot': '刷新外部快照',
  'datasource.preview': '预览数据',
}

export function actionLabel(action: string): string {
  return ACTION_LABEL[action] ?? action
}

/** What a type's card says below its name. */
export function typeNote(t: TypeView): string {
  if (t.direct) return t.versions || '可用'
  if (t.snapshots?.length) return '导入快照'
  // The platform cannot ship Oracle's driver.
  return t.type === 'ORACLE' ? '待管理员安装驱动' : '待管理员配置快照'
}

/** What the field naming the database asks for. */
export function databaseLabel(t: TypeView): string {
  if (t.type === 'ORACLE') return '服务名'
  return t.needsHost ? '数据库' : '内存库名称'
}

export function schemaHint(t: TypeView): string {
  if (t.type === 'ORACLE') return '表所在的 Schema，留空时使用账号同名的 Schema'
  const byDefault = `默认 ${t.defaultSchema ?? ''}`
  return t.type === 'SQLSERVER' ? `${byDefault}，须与账号的默认 Schema 一致` : byDefault
}

export function emptyForm(type: TypeView): FormState {
  return {
    key: '',
    name: '',
    description: '',
    host: '',
    port: type.defaultPort > 0 ? String(type.defaultPort) : '',
    database: '',
    schema: type.defaultSchema ?? '',
    username: '',
    password: '',
    sslMode: type.sslModes[0] ?? 'PREFERRED',
    connectTimeoutSeconds: '10',
    maxPoolSize: '8',
    params: '',
  }
}

export function formFrom(v: DataSourceView): FormState {
  const s = v.settings
  return {
    key: v.key,
    name: v.name,
    description: v.description ?? '',
    host: s.host ?? '',
    port: s.port == null ? '' : String(s.port),
    database: s.database ?? '',
    schema: s.schema ?? '',
    username: s.username ?? '',
    password: '',
    sslMode: s.sslMode ?? 'PREFERRED',
    connectTimeoutSeconds: String(s.connectTimeoutSeconds ?? 10),
    maxPoolSize: String(s.maxPoolSize ?? 8),
    params: Object.entries(s.params)
      .map(([k, val]) => `${k}=${val}`)
      .join('\n'),
  }
}

/** Parses {@code key=value} lines; blank lines and {@code #} comments are skipped. */
export function parseParams(text: string): Record<string, string> {
  const out: Record<string, string> = {}
  for (const raw of text.split('\n')) {
    const line = raw.trim()
    if (!line || line.startsWith('#')) continue
    const eq = line.indexOf('=')
    if (eq <= 0) throw new Error(`连接参数格式应为 名称=值：${line}`)
    out[line.slice(0, eq).trim()] = line.slice(eq + 1).trim()
  }
  return out
}

function int(text: string): number | null {
  const t = text.trim()
  return t === '' ? null : Number(t)
}

/** The request body for a form; the password is only sent when typed. */
export function toDraft(form: FormState, type: TypeView): DataSourceDraft {
  const draft: DataSourceDraft = {
    key: form.key.trim(),
    name: form.name.trim(),
    description: form.description.trim() || undefined,
    type: type.type,
    settings: {
      host: type.needsHost ? form.host.trim() : null,
      port: type.needsHost ? int(form.port) : null,
      database: form.database.trim(),
      schema: type.supportsSchema ? form.schema.trim() || null : null,
      username: form.username.trim(),
      sslMode: type.needsHost ? form.sslMode : null,
      connectTimeoutSeconds: int(form.connectTimeoutSeconds),
      maxPoolSize: int(form.maxPoolSize),
      params: parseParams(form.params),
    },
  }
  if (form.password !== '') draft.password = form.password
  return draft
}

/** Checks the form before it reaches the server; the server checks again. */
export function validateForm(form: FormState, type: TypeView, editing: boolean): FormErrors {
  const e: FormErrors = {}
  if (!editing && !KEY.test(form.key.trim())) {
    e.key = '以小写字母开头，只含小写字母、数字和下划线，2 到 40 位'
  }
  if (!form.name.trim()) e.name = '请填写显示名称'
  else if (form.name.trim().length > 64) e.name = '最长 64 个字符'
  if (form.description.trim().length > 500) e.description = '最长 500 个字符'
  if (type.needsHost) {
    if (!form.host.trim()) e.host = '请填写主机地址'
    const port = Number(form.port)
    if (!Number.isInteger(port) || port < 1 || port > 65535) e.port = '端口必须在 1 到 65535 之间'
  }
  if (type.type === 'ORACLE') {
    if (!SERVICE.test(form.database.trim())) e.database = '请填写服务名（字母、数字、_ $ . -）'
  } else if (!NAME.test(form.database.trim())) {
    e.database = '请填写数据库名（字母、数字、_ $ -）'
  }
  if (type.supportsSchema && form.schema.trim() && !NAME.test(form.schema.trim())) {
    e.schema = 'Schema 只能包含字母、数字、_ $ -'
  }
  if (!form.username.trim()) e.username = '请填写用户名'
  const timeout = Number(form.connectTimeoutSeconds)
  if (!Number.isInteger(timeout) || timeout < 1 || timeout > 120) {
    e.connectTimeoutSeconds = '1 到 120 秒'
  }
  const pool = Number(form.maxPoolSize)
  if (!Number.isInteger(pool) || pool < 1 || pool > 50) e.maxPoolSize = '1 到 50'
  try {
    parseParams(form.params)
  } catch (err) {
    e.params = (err as Error).message
  }
  return e
}

/**
 * Whether the form still points to the server and account the stored password belongs to. The
 * server refuses to use it anywhere else, so it has to be typed again.
 */
export function storedPasswordFits(form: FormState, saved: DataSourceView): boolean {
  const before = formFrom(saved)
  return (['host', 'port', 'username'] as const).every((k) => form[k].trim() === before[k].trim())
}

/** Identifies what was tested, so saving needs a passing test of exactly these settings. */
export function connectionFingerprint(form: FormState): string {
  return JSON.stringify([
    form.host,
    form.port,
    form.database,
    form.schema,
    form.username,
    form.password,
    form.sslMode,
    form.connectTimeoutSeconds,
    form.maxPoolSize,
    form.params,
  ])
}

export function formatTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export function syncText(s: SyncSummary | null | undefined): string {
  if (!s) return '尚未同步'
  const parts = [`${s.tables} 张表`, `${s.columns} 个字段`]
  const changes = [
    s.added ? `新增 ${s.added}` : '',
    s.removed ? `删除 ${s.removed}` : '',
    s.changed ? `变更 ${s.changed}` : '',
  ].filter(Boolean)
  parts.push(changes.length ? changes.join(' / ') : '无变化')
  if (s.truncated) parts.push('表数量超过上限，仅同步了前一部分')
  return `${formatTime(s.at)} · ${parts.join(' · ')}`
}

/** One changed table in words: 新增表 refunds, or 表 orders：字段 amount 由 INT 变为 BIGINT. */
export function changeText(c: TableChange): string {
  if (c.kind === 'ADDED') return `新增表 ${c.table}`
  if (c.kind === 'REMOVED') return `删除表 ${c.table}`
  const columns = c.columns.map((f) => {
    if (f.kind === 'ADDED') return `新增字段 ${f.name}（${f.to}）`
    if (f.kind === 'REMOVED') return `删除字段 ${f.name}`
    return `字段 ${f.name} 由 ${f.from} 变为 ${f.to}`
  })
  return `表 ${c.table}：${columns.join('；') || '字段顺序或主键有变化'}`
}

/** A refresh interval in the largest unit that divides it: 每 6 小时, 每 90 分钟. */
export function everyText(seconds: number): string {
  const units: [number, string][] = [
    [86400, '天'],
    [3600, '小时'],
    [60, '分钟'],
  ]
  const [size, unit] = units.find(([n]) => seconds % n === 0) ?? [1, '秒']
  return `每 ${seconds / size} ${unit}`
}

export function refreshScheduleText(r: SnapshotRefreshView): string {
  if (r.everySeconds <= 0) return '未开启定时刷新，由部署配置管理'
  return (
    `${everyText(r.everySeconds)}自动刷新` + (r.nextAt ? ` · 下次 ${formatTime(r.nextAt)}` : '')
  )
}

/** What incremental merging did, and how far it can be trusted. */
export function mergeText(m: NonNullable<SnapshotRefreshView['merge']>): string {
  const n = (value: number) => value.toLocaleString('zh-CN')
  return (
    `增量合并 · 共 ${n(m.rows)} 行，最近一次变化 ${n(m.changed)} 行 · ` +
    `${formatTime(m.fullAt)} 全量核对，` +
    (m.corrected > 0 ? `修正了增量漏掉的 ${n(m.corrected)} 行` : '没有遗漏') +
    ` · ${formatTime(m.nextFullAt)} 后再次核对`
  )
}

/** When the snapshot was last refreshed, by whom and with what result. */
export function refreshResultText(r: SnapshotRefreshView): string {
  if (!r.lastAt) return '导入后尚未刷新'
  const how = r.automatic ? '自动' : '手动'
  return `${formatTime(r.lastAt)} · ${how}刷新${r.ok ? '成功' : '失败'}`
}
