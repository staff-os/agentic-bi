import {
  specialMeasure,
  type FilterNode,
  type FilterState,
  type TimeRange,
  type Widget,
} from './dashboard'
import { DEFAULT_READINESS, type Readiness } from './freshness'

/** Subscriptions and alert rules, as the monitor API reads and writes them. */

export type Every = 'day' | 'week' | 'month'
export type Weekday = 'mon' | 'tue' | 'wed' | 'thu' | 'fri' | 'sat' | 'sun'
export const enterpriseChannels = {
  wecom: '企业微信',
  dingtalk: '钉钉',
  feishu: '飞书',
  webhook: 'Webhook',
} as const
export type ChannelKey = 'inbox' | 'email' | keyof typeof enterpriseChannels
export function commonRoutes(users: string[], people: Recipient[]) {
  return (Object.keys(enterpriseChannels) as (keyof typeof enterpriseChannels)[]).filter(
    (k) =>
      users.length > 0 &&
      users.every((id) => people.find((p) => p.user === id)?.routes?.includes(k)),
  )
}
export type Grain = 'day' | 'week' | 'month'
export type Compare = 'dod' | 'wow' | 'mom' | 'yoy'
export type Direction = 'down' | 'up' | 'either'
export type ThresholdOp = '<' | '<=' | '>' | '>='

export interface CadenceSpec {
  every: Every
  days?: Weekday[]
  day?: number
  time: string
}

export interface SubscriptionSpec {
  type: 'subscription'
  dashboard: string
  widgets?: string[]
  filters?: { time?: TimeRange; dimensions?: Record<string, string[]> }
  cadence: CadenceSpec
  recipients: string[]
  channels: ChannelKey[]
  skipEmpty?: boolean
  readiness?: Readiness
}

export type ConditionSpec =
  | { kind: 'threshold'; op: ThresholdOp; value: number }
  | { kind: 'change'; compare: Compare; direction: Direction; percent: number }
  | { kind: 'anomaly'; direction: Direction }

export type Match = 'all' | 'any'

/** One condition, or several joined one level deep. */
export type AlertConditions =
  | { condition: ConditionSpec; match?: undefined; conditions?: undefined }
  | { condition?: undefined; match: Match; conditions: ConditionSpec[] }

export type AlertSpec = AlertConditions & {
  type: 'alert'
  metric: string
  grain: Grain
  where?: Record<string, string[]>
  splitBy?: string
  time: string
  recipients: string[]
  channels: ChannelKey[]
  readiness?: Readiness
  /** Whether a fired alert is analyzed automatically; left out when it is not. */
  analyze?: boolean
}

export type MonitorSpec = SubscriptionSpec | AlertSpec
export type ItemKind = 'SUBSCRIPTION' | 'ALERT'
export type RunStatus = 'SENT' | 'SKIPPED' | 'PARTIAL' | 'FAILED' | 'TRIGGERED' | 'QUIET'

export interface RecipientResult {
  user: string
  status: RunStatus
  note?: string | null
}

export interface MonitorRun {
  id: string
  itemId: string
  firedAt: string
  manual: boolean
  status: RunStatus
  summary: string
  recipients: RecipientResult[]
  createdAt: string
}

export interface MonitorItemView {
  id: string
  kind: ItemKind
  name: string
  owner: string
  spec: MonitorSpec
  enabled: boolean
  pausedReason?: string | null
  failures: number
  cadence: string
  next?: string | null
  target: string
  condition?: string | null
  last?: MonitorRun | null
  canEdit: boolean
  updatedAt: string
  version: number
  /** Why a due run is being held until its data is updated. */
  waiting?: string | null
}

export interface Recipient {
  user: string
  name: string
  routes?: string[]
  email: boolean
}

export interface TrialRow {
  member?: string | null
  value: string
  base?: string | null
  rate?: string | null
  fired: boolean
  /** What each condition found, in the rule's order. */
  conditions: TrialCondition[]
}

export interface TrialCondition {
  label: string
  met: boolean
  /** Whether there was enough data to tell. */
  judged: boolean
  /** The change or the normal range, or why it could not be judged. */
  detail?: string | null
}

export interface Trial {
  qualityNote?: string | null
  period: string
  checks: TrialRow[]
}

export type MessageKind = 'SUBSCRIPTION' | 'ALERT' | 'SYSTEM'

export interface MessageBlock {
  type: 'kpi' | 'table' | 'text' | 'note'
  title: string
  text?: string | null
  columns?: string[]
  rows?: string[][]
}

export interface MessageAction {
  kind:
    | 'open_dashboard'
    | 'ask'
    | 'open_item'
    | 'open_incident'
    | 'rate_analysis'
    | 'open_dataset'
    | 'open_datasource'
    | 'open_metric'
    | 'renew_access'
  label: string
  target: string
}

export interface InboxMessage {
  id: string
  kind: MessageKind
  itemId?: string | null
  title: string
  body: { blocks: MessageBlock[]; actions: MessageAction[] }
  createdAt: string
  readAt?: string | null
}

export type IncidentStatus = 'OPEN' | 'RECOVERED' | 'ENDED'
export type Handling = 'NEW' | 'ACKNOWLEDGED' | 'WORKING' | 'CLOSED'

/** An anomaly an alert found for the caller, from its first period to its recovery. */
export interface Incident {
  id: string
  itemId: string
  rule: string
  subject: string
  grain: Grain
  status: IncidentStatus
  handling: Handling
  note?: string | null
  started: string
  latest: string
  periods: number
  figure: string
  recovered?: string | null
  updatedAt: string
}

export const INCIDENT_STATUS_LABEL: Record<IncidentStatus, string> = {
  OPEN: '持续中',
  RECOVERED: '已恢复',
  ENDED: '已停止跟踪',
}

export const HANDLING_LABEL: Record<Handling, string> = {
  NEW: '待确认',
  ACKNOWLEDGED: '已确认',
  WORKING: '处理中',
  CLOSED: '已关闭',
}

/** The states a person can choose; once handled, an anomaly is not new again. */
export function handlingChoices(now: Handling): Handling[] {
  const all: Handling[] = ['ACKNOWLEDGED', 'WORKING', 'CLOSED']
  return now === 'NEW' ? ['NEW', ...all] : all
}

const PERIOD_UNIT: Record<Grain, string> = { day: '天', week: '周', month: '个月' }

/** How long an anomaly has lasted, e.g. 12-08 起，触发 3 天，12-11 恢复. */
export function incidentSpan(i: Incident): string {
  const day = (d: string) => d.slice(5)
  const text = `${day(i.started)} 起，触发 ${i.periods} ${PERIOD_UNIT[i.grain]}`
  return i.recovered ? `${text}，${day(i.recovered)} 恢复` : text
}

export const WEEKDAYS: [Weekday, string][] = [
  ['mon', '一'],
  ['tue', '二'],
  ['wed', '三'],
  ['thu', '四'],
  ['fri', '五'],
  ['sat', '六'],
  ['sun', '日'],
]

export const COMPARE_LABEL: Record<Compare, string> = {
  dod: '日环比',
  wow: '周环比',
  mom: '月环比',
  yoy: '同比',
}

/** Comparisons that make sense for each check period, as the server allows them. */
export const COMPARES: Record<Grain, Compare[]> = {
  day: ['dod', 'wow', 'yoy'],
  week: ['wow', 'yoy'],
  month: ['mom', 'yoy'],
}

export const GRAIN_LABEL: Record<Grain, string> = {
  day: '每天检查昨天',
  week: '每周一检查上周',
  month: '每月 1 日检查上月',
}

export const DIRECTION_LABEL: Record<Direction, string> = {
  down: '下降',
  up: '上涨',
  either: '变化',
}

export const ANOMALY_DIRECTION_LABEL: Record<Direction, string> = {
  down: '下降',
  up: '上涨',
  either: '波动',
}

export const OP_LABEL: Record<ThresholdOp, string> = {
  '<': '低于',
  '<=': '不高于',
  '>': '高于',
  '>=': '不低于',
}

export const CONDITION_KIND_LABEL: Record<ConditionForm['kind'], string> = {
  change: '同环比',
  threshold: '阈值',
  anomaly: '异常波动',
}

export const MATCH_LABEL: Record<Match, string> = {
  all: '全部满足',
  any: '任一满足',
}

/** What an anomaly condition needs before it can be judged, as the server requires. */
export const ANOMALY_HISTORY: Record<Grain, string> = {
  day: '连续 15 天',
  week: '连续 8 周',
  month: '连续 8 个月',
}

export const MAX_CONDITIONS = 5

export const RUN_STATUS_LABEL: Record<RunStatus, string> = {
  SENT: '已发送',
  SKIPPED: '已跳过',
  PARTIAL: '部分失败',
  FAILED: '失败',
  TRIGGERED: '已触发',
  QUIET: '未触发',
}

export const MESSAGE_KIND_LABEL: Record<MessageKind, string> = {
  SUBSCRIPTION: '订阅',
  ALERT: '告警',
  SYSTEM: '系统',
}

export const MAX_RECIPIENTS = 50
export const MAX_NAME = 64

const ZONE = 'Asia/Shanghai'

/** Month-day hour:minute in the platform's time zone, e.g. 12-21 09:00. */
export function shortTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const parts = new Intl.DateTimeFormat('zh-CN', {
    timeZone: ZONE,
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(new Date(iso))
  const get = (t: string) => parts.find((p) => p.type === t)?.value ?? ''
  return `${get('month')}-${get('day')} ${get('hour')}:${get('minute')}`
}

/** What the state column says. */
export function itemState(item: MonitorItemView): string {
  if (item.enabled) return '运行中'
  return item.pausedReason ? '已自动暂停' : '已暂停'
}

/** How the cadence reads, the same way the server says it. */
export function cadenceLabel(c: CadenceSpec): string {
  if (c.every === 'day') return `每天 ${c.time}`
  if (c.every === 'month') return `每月 ${c.day ?? 1} 日 ${c.time}`
  const order = WEEKDAYS.map(([k]) => k)
  const days = [...(c.days ?? [])].sort((a, b) => order.indexOf(a) - order.indexOf(b))
  const names = days.map((d) => WEEKDAYS.find(([k]) => k === d)?.[1] ?? d)
  return `每周${names.join('、')} ${c.time}`
}

/** Adds or removes a weekday, keeping the week order. */
export function toggleDay(days: Weekday[], day: Weekday): Weekday[] {
  const next = days.includes(day) ? days.filter((d) => d !== day) : [...days, day]
  const order = WEEKDAYS.map(([k]) => k)
  return next.sort((a, b) => order.indexOf(a) - order.indexOf(b))
}

/** Adds a recipient once; removes one. */
export function addRecipient(list: string[], user: string): string[] {
  return list.includes(user) ? list : [...list, user]
}

export function removeRecipient(list: string[], user: string): string[] {
  return list.filter((u) => u !== user)
}

/** Items saved before readiness existed do not wait. */
const NO_WAIT: Readiness = { wait: false, maxHours: 4, onTimeout: 'send' }

/** The subscription dialog's fields. */
export interface SubscriptionForm {
  name: string
  cadence: CadenceSpec
  allWidgets: boolean
  widgets: string[]
  recipients: string[]
  channels: ChannelKey[]
  skipEmpty: boolean
  readiness: Readiness
}

/** A new subscription of a dashboard for the person subscribing, every Monday at 09:00. */
export function newSubscription(title: string, me: string): SubscriptionForm {
  return {
    name: `${title} · 每周一`.slice(0, MAX_NAME),
    cadence: { every: 'week', days: ['mon'], time: '09:00' },
    allWidgets: true,
    widgets: [],
    recipients: [me],
    channels: ['inbox'],
    skipEmpty: true,
    readiness: DEFAULT_READINESS,
  }
}

/** The dialog's fields from a stored subscription. */
export function subscriptionForm(name: string, s: SubscriptionSpec): SubscriptionForm {
  const widgets = s.widgets ?? []
  return {
    name,
    cadence: { ...s.cadence, days: s.cadence.days ?? [] },
    allWidgets: widgets.length === 0,
    widgets,
    recipients: s.recipients,
    channels: s.channels,
    skipEmpty: s.skipEmpty ?? true,
    readiness: s.readiness ?? NO_WAIT,
  }
}

/** What is wrong with the form, or null when it can be saved. */
export function subscriptionProblem(f: SubscriptionForm): string | null {
  return (
    common(f.name, f.recipients, f.channels) ??
    cadenceProblem(f.cadence) ??
    (!f.allWidgets && f.widgets.length === 0 ? '至少选择一个组件' : null)
  )
}

function common(name: string, recipients: string[], channels: ChannelKey[]): string | null {
  if (!name.trim()) return '请填写名称'
  if (name.trim().length > MAX_NAME) return `名称最多 ${MAX_NAME} 个字`
  if (recipients.length === 0) return '至少添加一位收件人'
  if (recipients.length > MAX_RECIPIENTS) return `收件人最多 ${MAX_RECIPIENTS} 位`
  if (channels.length === 0) return '至少选择一个渠道'
  return null
}

function cadenceProblem(c: CadenceSpec): string | null {
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(c.time)) return '时刻格式应为 HH:mm'
  if (c.every === 'week' && (c.days ?? []).length === 0) return '每周推送至少选择一天'
  if (c.every === 'month' && !(c.day && c.day >= 1 && c.day <= 28))
    return '每月推送的日期只能是 1–28 日'
  return null
}

/** The request body for a subscription, with the dashboard's current filters. */
export function subscriptionSpec(
  dashboard: string,
  f: SubscriptionForm,
  filters: FilterState | null,
): SubscriptionSpec {
  const cadence: CadenceSpec =
    f.cadence.every === 'week'
      ? { every: 'week', days: f.cadence.days, time: f.cadence.time }
      : f.cadence.every === 'month'
        ? { every: 'month', day: f.cadence.day, time: f.cadence.time }
        : { every: 'day', time: f.cadence.time }
  const spec: SubscriptionSpec = {
    type: 'subscription',
    dashboard,
    widgets: f.allWidgets ? [] : f.widgets,
    cadence,
    recipients: f.recipients,
    channels: f.channels,
    skipEmpty: f.skipEmpty,
    readiness: f.readiness,
  }
  if (filters) {
    const dimensions = Object.fromEntries(
      Object.entries(filters.dimensions).filter(([, v]) => v.length > 0),
    )
    spec.filters = { dimensions }
    if (filters.time) spec.filters.time = filters.time
  }
  return spec
}

/** One condition's fields. Those of the other kinds are kept while the kind changes. */
export interface ConditionForm {
  kind: ConditionSpec['kind']
  compare: Compare
  direction: Direction
  percent: string
  op: ThresholdOp
  value: string
}

/** The alert dialog's fields. Numbers are kept as typed. */
export interface AlertForm {
  name: string
  metric: string
  grain: Grain
  time: string
  match: Match
  conditions: ConditionForm[]
  where: Record<string, string[]>
  splitBy: string
  recipients: string[]
  channels: ChannelKey[]
  readiness: Readiness
  analyze: boolean
}

/** A change condition: down more than 10% against the period's usual comparison. */
export function newCondition(grain: Grain): ConditionForm {
  return {
    kind: 'change',
    compare: grain === 'month' ? 'mom' : 'wow',
    direction: 'down',
    percent: '10',
    op: '<',
    value: '',
  }
}

/** Adds an anomaly condition, the usual second one, or a change when there is one already. */
export function addCondition(f: AlertForm): AlertForm {
  if (f.conditions.length >= MAX_CONDITIONS) return f
  const next = newCondition(f.grain)
  const kind = f.conditions.some((c) => c.kind === 'anomaly') ? 'change' : 'anomaly'
  return { ...f, conditions: [...f.conditions, { ...next, kind }] }
}

export function setCondition(f: AlertForm, i: number, patch: Partial<ConditionForm>): AlertForm {
  return { ...f, conditions: f.conditions.map((c, j) => (j === i ? { ...c, ...patch } : c)) }
}

export function removeCondition(f: AlertForm, i: number): AlertForm {
  if (f.conditions.length <= 1) return f
  return { ...f, conditions: f.conditions.filter((_, j) => j !== i) }
}

/**
 * A new alert on a metric: week over week down more than 10%, checked Mondays at 09:00. Whether it
 * starts with the automatic analysis is up to the tenant.
 */
export function newAlert(metric: string, me: string, analyze = false): AlertForm {
  return {
    name: '',
    metric,
    grain: 'week',
    time: '09:00',
    match: 'all',
    conditions: [newCondition('week')],
    where: {},
    splitBy: '',
    recipients: [me],
    channels: ['inbox'],
    readiness: DEFAULT_READINESS,
    analyze,
  }
}

function conditionForm(c: ConditionSpec, grain: Grain): ConditionForm {
  const base = newCondition(grain)
  if (c.kind === 'change') return { ...base, ...c, percent: String(c.percent) }
  if (c.kind === 'threshold') return { ...base, ...c, value: String(c.value) }
  return { ...base, ...c }
}

/** The dialog's fields from a stored alert. */
export function alertForm(name: string, a: AlertSpec): AlertForm {
  return {
    ...newAlert(a.metric, ''),
    name,
    grain: a.grain,
    time: a.time,
    match: a.match ?? 'all',
    conditions: (a.conditions ?? [a.condition]).map((c) => conditionForm(c, a.grain)),
    where: a.where ?? {},
    splitBy: a.splitBy ?? '',
    recipients: a.recipients,
    channels: a.channels,
    readiness: a.readiness ?? NO_WAIT,
    analyze: a.analyze ?? false,
  }
}

const GRAIN_OF_RANGE: Record<string, Grain> = {
  today: 'day',
  yesterday: 'day',
  this_week: 'week',
  last_week: 'week',
  this_month: 'month',
  last_month: 'month',
}

/** An alert on a KPI widget's metric, with its filters and the period it shows. */
export function alertFromWidget(w: Widget, me: string): AlertForm {
  const q = w.query
  if (
    w.kind === 'goalProgress' ||
    !q?.time?.range ||
    specialMeasure(q) ||
    q.metrics.length !== 1 ||
    q.time.range.start ||
    q.time.range.end
  )
    throw new Error('该组件不能完整转换为周期告警。')
  const form = newAlert(q?.metrics[0]?.metric ?? '', me)
  const grain = GRAIN_OF_RANGE[q?.time?.range?.relative ?? ''] ?? 'week'
  const compare = q?.time?.compare?.find((c): c is Compare =>
    (COMPARES[grain] as string[]).includes(c),
  )
  return {
    ...form,
    name: `${w.title || '指标'}告警`.slice(0, MAX_NAME),
    grain,
    conditions: [{ ...newCondition(grain), compare: compare ?? COMPARES[grain][0] ?? 'yoy' }],
    where: inFilters(q?.filters),
  }
}

/** Dimension = value conditions of a filter tree; anything else is left out. */
export function inFilters(node: FilterNode | undefined): Record<string, string[]> {
  const out: Record<string, string[]> = {}
  const visit = (n: FilterNode | undefined) => {
    if (!n) return
    if (n.and) n.and.forEach(visit)
    if (!n.field || !n.op) return
    if (['in', 'eq', '='].includes(n.op) && n.value !== undefined) {
      const values = Array.isArray(n.value) ? n.value.map(String) : [String(n.value)]
      out[n.field] = [...(out[n.field] ?? []), ...values]
    }
  }
  visit(node)
  return out
}

/** Switching the period keeps comparisons that still fit, or takes the first that does. */
export function withGrain(f: AlertForm, grain: Grain): AlertForm {
  const conditions = f.conditions.map((c) => ({
    ...c,
    compare: COMPARES[grain].includes(c.compare) ? c.compare : (COMPARES[grain][0] ?? 'yoy'),
  }))
  return { ...f, grain, conditions }
}

/** Sets the values of one condition; an empty list removes it. */
export function setWhere(
  where: Record<string, string[]>,
  dimension: string,
  values: string[],
): Record<string, string[]> {
  const next = Object.fromEntries(Object.entries(where).filter(([k]) => k !== dimension))
  return values.length > 0 ? { ...next, [dimension]: values } : next
}

/** How a condition did, in the words the messages use. */
export function conditionState(c: TrialCondition): string {
  if (c.met) return '已满足'
  return c.judged ? '未满足' : '无法判断'
}

/** What is wrong with the form for a trial (no name or recipients needed), or null. */
export function alertQueryProblem(f: AlertForm): string | null {
  if (!f.metric) return '请选择指标'
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(f.time)) return '时刻格式应为 HH:mm'
  if (f.splitBy && f.where[f.splitBy]) return '拆分的维度不能同时作为条件'
  for (const [i, c] of f.conditions.entries()) {
    const problem = conditionProblem(c)
    if (problem) return f.conditions.length > 1 ? `条件 ${i + 1}：${problem}` : problem
  }
  const specs = f.conditions.map((c) => JSON.stringify(conditionSpec(c)))
  return new Set(specs).size < specs.length ? '告警条件不能重复' : null
}

function conditionProblem(c: ConditionForm): string | null {
  if (c.kind === 'change') {
    const p = Number(c.percent)
    if (!c.percent.trim() || !Number.isFinite(p) || p <= 0 || p > 1000)
      return '变化幅度需在 0–1000% 之间'
  }
  if (c.kind === 'threshold' && (!c.value.trim() || !Number.isFinite(Number(c.value))))
    return '阈值需要是数字'
  return null
}

function conditionSpec(c: ConditionForm): ConditionSpec {
  if (c.kind === 'change')
    return {
      kind: 'change',
      compare: c.compare,
      direction: c.direction,
      percent: Number(c.percent),
    }
  if (c.kind === 'threshold') return { kind: 'threshold', op: c.op, value: Number(c.value) }
  return { kind: 'anomaly', direction: c.direction }
}

/** What is wrong with the form, or null when it can be saved. */
export function alertProblem(f: AlertForm): string | null {
  return common(f.name, f.recipients, f.channels) ?? alertQueryProblem(f)
}

/** The request body for an alert. */
export function alertSpec(f: AlertForm): AlertSpec {
  const [first, ...rest] = f.conditions.map(conditionSpec)
  const conditions: AlertConditions =
    first && rest.length === 0
      ? { condition: first }
      : { match: f.match, conditions: first ? [first, ...rest] : [] }
  const spec: AlertSpec = {
    type: 'alert',
    metric: f.metric,
    grain: f.grain,
    where: f.where,
    ...conditions,
    time: f.time,
    recipients: f.recipients,
    channels: f.channels,
    readiness: f.readiness,
  }
  if (f.splitBy) spec.splitBy = f.splitBy
  if (f.analyze) spec.analyze = true
  return spec
}

/** The conditions as they read, for the dialog's summary line. */
export function conditionLabel(f: AlertForm, metricName: string): string {
  const all = f.conditions.map((c) => {
    if (c.kind === 'change')
      return `${COMPARE_LABEL[c.compare]}${DIRECTION_LABEL[c.direction]}超过 ${c.percent || '?'}%`
    if (c.kind === 'anomaly') return `异常${ANOMALY_DIRECTION_LABEL[c.direction]}`
    return `${metricName}${OP_LABEL[c.op]} ${c.value || '?'}`
  })
  return all.length > 1 ? `${MATCH_LABEL[f.match]}：${all.join('；')}` : all.join('')
}

/** Plain text of a message for previews (first lines). */
export function messagePreview(m: InboxMessage): string {
  return m.body.blocks
    .map((b) => (b.type === 'table' ? b.title : b.text ? `${b.title}：${b.text}` : b.title))
    .join(' · ')
}
