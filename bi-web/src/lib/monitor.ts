import type { FilterNode, FilterState, TimeRange, Widget } from './dashboard'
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

export interface AlertSpec {
  type: 'alert'
  metric: string
  grain: Grain
  where?: Record<string, string[]>
  splitBy?: string
  condition: ConditionSpec
  time: string
  recipients: string[]
  channels: ChannelKey[]
  readiness?: Readiness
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
}

export interface Trial {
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
  kind: 'open_dashboard' | 'ask' | 'open_item' | 'open_dataset' | 'open_datasource' | 'open_metric'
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

export const OP_LABEL: Record<ThresholdOp, string> = {
  '<': '低于',
  '<=': '不高于',
  '>': '高于',
  '>=': '不低于',
}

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

/** The alert dialog's fields. Numbers are kept as typed. */
export interface AlertForm {
  name: string
  metric: string
  grain: Grain
  time: string
  kind: 'change' | 'threshold'
  compare: Compare
  direction: Direction
  percent: string
  op: ThresholdOp
  value: string
  where: Record<string, string[]>
  splitBy: string
  recipients: string[]
  channels: ChannelKey[]
  readiness: Readiness
}

/** A new alert on a metric: week over week down more than 10%, checked Mondays at 09:00. */
export function newAlert(metric: string, me: string): AlertForm {
  return {
    name: '',
    metric,
    grain: 'week',
    time: '09:00',
    kind: 'change',
    compare: 'wow',
    direction: 'down',
    percent: '10',
    op: '<',
    value: '',
    where: {},
    splitBy: '',
    recipients: [me],
    channels: ['inbox'],
    readiness: DEFAULT_READINESS,
  }
}

/** The dialog's fields from a stored alert. */
export function alertForm(name: string, a: AlertSpec): AlertForm {
  const base = newAlert(a.metric, '')
  const c = a.condition
  return {
    ...base,
    name,
    grain: a.grain,
    time: a.time,
    kind: c.kind,
    compare: c.kind === 'change' ? c.compare : base.compare,
    direction: c.kind === 'change' ? c.direction : base.direction,
    percent: c.kind === 'change' ? String(c.percent) : base.percent,
    op: c.kind === 'threshold' ? c.op : base.op,
    value: c.kind === 'threshold' ? String(c.value) : '',
    where: a.where ?? {},
    splitBy: a.splitBy ?? '',
    recipients: a.recipients,
    channels: a.channels,
    readiness: a.readiness ?? NO_WAIT,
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
  const form = newAlert(q?.metrics[0]?.metric ?? '', me)
  const grain = GRAIN_OF_RANGE[q?.time?.range?.relative ?? ''] ?? 'week'
  const compare = q?.time?.compare?.find((c): c is Compare =>
    (COMPARES[grain] as string[]).includes(c),
  )
  return {
    ...form,
    name: `${w.title || '指标'}告警`.slice(0, MAX_NAME),
    grain,
    compare: compare ?? COMPARES[grain][0] ?? 'yoy',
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
    if ((n.op === 'in' || n.op === '=') && n.value !== undefined) {
      const values = Array.isArray(n.value) ? n.value.map(String) : [String(n.value)]
      out[n.field] = [...(out[n.field] ?? []), ...values]
    }
  }
  visit(node)
  return out
}

/** Switching the period keeps a comparison that still fits, or takes the first that does. */
export function withGrain(f: AlertForm, grain: Grain): AlertForm {
  const compare = COMPARES[grain].includes(f.compare) ? f.compare : (COMPARES[grain][0] ?? 'yoy')
  return { ...f, grain, compare }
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

/** What is wrong with the form for a trial (no name or recipients needed), or null. */
export function alertQueryProblem(f: AlertForm): string | null {
  if (!f.metric) return '请选择指标'
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(f.time)) return '时刻格式应为 HH:mm'
  if (f.splitBy && f.where[f.splitBy]) return '拆分的维度不能同时作为条件'
  if (f.kind === 'change') {
    const p = Number(f.percent)
    if (!f.percent.trim() || !Number.isFinite(p) || p <= 0 || p > 1000)
      return '变化幅度需在 0–1000% 之间'
  } else if (!f.value.trim() || !Number.isFinite(Number(f.value))) {
    return '阈值需要是数字'
  }
  return null
}

/** What is wrong with the form, or null when it can be saved. */
export function alertProblem(f: AlertForm): string | null {
  return common(f.name, f.recipients, f.channels) ?? alertQueryProblem(f)
}

/** The request body for an alert. */
export function alertSpec(f: AlertForm): AlertSpec {
  const condition: ConditionSpec =
    f.kind === 'change'
      ? { kind: 'change', compare: f.compare, direction: f.direction, percent: Number(f.percent) }
      : { kind: 'threshold', op: f.op, value: Number(f.value) }
  const spec: AlertSpec = {
    type: 'alert',
    metric: f.metric,
    grain: f.grain,
    where: f.where,
    condition,
    time: f.time,
    recipients: f.recipients,
    channels: f.channels,
    readiness: f.readiness,
  }
  if (f.splitBy) spec.splitBy = f.splitBy
  return spec
}

/** The condition as it reads, for the dialog's summary line. */
export function conditionLabel(f: AlertForm, metricName: string): string {
  if (f.kind === 'change') {
    return `${COMPARE_LABEL[f.compare]}${DIRECTION_LABEL[f.direction]}超过 ${f.percent || '?'}%`
  }
  return `${metricName}${OP_LABEL[f.op]} ${f.value || '?'}`
}

/** Plain text of a message for previews (first lines). */
export function messagePreview(m: InboxMessage): string {
  return m.body.blocks
    .map((b) => (b.type === 'table' ? b.title : b.text ? `${b.title}：${b.text}` : b.title))
    .join(' · ')
}
