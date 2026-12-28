import { formatTime } from './datasource'

/** Data freshness: how current each dataset is, as shown on answers, widgets and the dataset page. */

export type FreshnessStatus = 'FRESH' | 'LATE' | 'UNKNOWN' | 'UNDECLARED'

/** One dataset behind a result. */
export interface DataFreshness {
  dataset: string
  name: string
  latest: string | null
  status: FreshnessStatus | string
  note: string | null
  /** The latest hour, for datasets updated by the hour. */
  latestAt?: string | null
}

/** One dataset's freshness, as its page shows it. */
export interface DatasetFreshness {
  dataset: string
  name: string
  dataSource: string
  rule: string
  ruleText: string | null
  probeable: boolean
  latest: string | null
  expected: string | null
  status: FreshnessStatus
  statusLabel: string
  note: string | null
  checkedAt: string | null
  changedAt: string | null
  notifiedAt: string | null
  latestAt?: string | null
  expectedAt?: string | null
}

export type SyncFrequency = 'HOURLY' | 'DAILY' | 'WEEKLY'

export const SYNC_HOURS = [1, 2, 3, 4, 6, 8, 12]
export const WEEKDAYS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']

/** When a scheduled sync runs; weekday is 1 (Monday) to 7. */
export interface SyncTiming {
  enabled: boolean
  time: string
  frequency: SyncFrequency
  everyHours: number
  weekday: number
}

/** 每 6 小时（从 03:30 起算）, 每天 03:30, 每周五 03:30. */
export function timingText(t: SyncTiming): string {
  if (t.frequency === 'HOURLY') return `每 ${t.everyHours} 小时（从 ${t.time} 起算）`
  if (t.frequency === 'WEEKLY') return `每${WEEKDAYS[t.weekday - 1] ?? '周'} ${t.time} `
  return `每天 ${t.time} `
}

/** A data source's scheduled metadata sync. */
export interface SyncScheduleView extends SyncTiming {
  dataSource: string
  available: boolean
  next: string | null
  lastRun: string | null
  lastResult: string | null
  lastOk: boolean
}

/** Whether a scheduled send waits for its data. */
export interface Readiness {
  wait: boolean
  maxHours: number
  onTimeout: 'send' | 'skip'
}

/** What a new subscription or alert proposes. */
export const DEFAULT_READINESS: Readiness = { wait: true, maxHours: 4, onTimeout: 'send' }

export const WAIT_HOURS = [1, 2, 4, 8]

/** {@code 2026-12-14} as {@code 12-14}. */
export function shortDay(day: string | null | undefined): string {
  return day ? day.slice(5, 10) : '无数据'
}

/** How far a dataset reaches: {@code 12-14}, or {@code 12-14 09:00} when it is updated hourly. */
export function throughText(f: { latest: string | null; latestAt?: string | null }): string {
  return f.latestAt ? `${shortDay(f.latest)} ${f.latestAt.slice(11, 16)}` : shortDay(f.latest)
}

/** Business dates have no timezone. A daily result covers the whole day, after every hourly result. */
export function freshnessReach(f: { latest: string | null; latestAt?: string | null }) {
  return f.latestAt ?? `${f.latest ?? ''}T24`
}

/** The dataset that reaches least far; a date without an hour covers its whole day. */
export function earliestOf<T extends { latest: string | null; latestAt?: string | null }>(
  list: T[],
): T | null {
  return list
    .filter((f) => f.latest !== null)
    .reduce<T | null>((a, b) => (a === null || freshnessReach(b) < freshnessReach(a) ? b : a), null)
}

/**
 * The line under a result: the earliest date among its datasets, whether any is late, and the
 * reasons for a tooltip. Null when nothing is known.
 */
export function freshnessLine(
  list: DataFreshness[] | undefined,
): { text: string; late: boolean; detail: string } | null {
  const known = (list ?? []).filter((f) => f.latest !== null || f.status === 'LATE')
  if (known.length === 0) return null
  const late = known.filter((f) => f.status === 'LATE')
  return {
    text: `数据截至 ${throughText(earliestOf(known) ?? { latest: null })}`,
    late: late.length > 0,
    detail: late
      .map((f) => f.note ?? `${f.name}数据延迟`)
      .concat(late.length === 0 ? known.map((f) => `${f.name}：截至 ${throughText(f)}`) : [])
      .join('\n'),
  }
}

/** A badge tone for a status. */
export function statusTone(status: string): 'ok' | 'bad' | 'muted' {
  if (status === 'FRESH') return 'ok'
  if (status === 'LATE') return 'bad'
  return 'muted'
}

const RULE =
  /^(?:T\+(\d) (\d{2}:\d{2})|H\+(\d{1,2})(?: (\d{2}:\d{2})-(\d{2}:\d{2}))?)(?: @([A-Za-z_]\w{0,63}))?$/

/** A declared update time: by the day, or by the hour within the hours that produce data. */
export interface FreshnessRule {
  unit: 'DAY' | 'HOUR'
  /** Days or hours. */
  lag: number
  /** When a day's data is due. */
  time: string
  /** Hours that produce data; both 00:00 for the whole day. */
  from: string
  to: string
  /** The partition column to look at; empty for the time field. */
  column: string
}

export const DAILY: FreshnessRule = {
  unit: 'DAY',
  lag: 1,
  time: '06:00',
  from: '00:00',
  to: '00:00',
  column: '',
}

/** The parts of a declared rule; null when it is empty or malformed. */
export function parseRule(text: string): FreshnessRule | null {
  const m = RULE.exec(text.trim())
  if (!m) return null
  const column = m[6] ?? ''
  if (m[3] === undefined) return { ...DAILY, lag: Number(m[1]), time: m[2] ?? '', column }
  return {
    ...DAILY,
    unit: 'HOUR',
    lag: Number(m[3]),
    from: m[4] ?? '00:00',
    to: m[5] ?? '00:00',
    column,
  }
}

const allDay = (r: FreshnessRule) => r.from === '00:00' && r.to === '00:00'

/** The rule text for its parts. */
export function ruleOf(r: FreshnessRule): string {
  const rule =
    r.unit === 'DAY' ? `T+${r.lag} ${r.time}` : `H+${r.lag}${allDay(r) ? '' : ` ${r.from}-${r.to}`}`
  return r.column ? `${rule} @${r.column}` : rule
}

/** Why a rule text is wrong, or null when it is empty or well formed. */
export function ruleProblem(text: string): string | null {
  const t = text.trim()
  if (t === '') return null
  const p = parseRule(t)
  if (!p) return '格式应为「T+N HH:MM」，例如 T+1 06:00'
  const invalid = [p.time, p.from, p.to].some((t) => t > '23:59' || Number(t.slice(3)) > 59)
  if (invalid) return '时间应在 00:00 到 23:59 之间'
  if (p.unit === 'DAY') return p.lag > 7 ? '最多延迟 7 天' : null
  if (p.lag < 1 || p.lag > 24) return '延迟应为 1 到 24 小时'
  return p.to !== '00:00' && p.from >= p.to ? '结束时间应晚于开始时间' : null
}

/** A rule in words. */
export function describeRule(r: FreshnessRule): string {
  const by = r.column ? `（按分区列 ${r.column} 检查）` : ''
  if (r.unit === 'HOUR') {
    const hours = allDay(r) ? '' : `每天 ${r.from}-${r.to} 产生数据，`
    return `${hours}应包含 ${r.lag} 小时前的数据${by}`
  }
  const day = ['今天', '昨天', '前天'][r.lag] ?? `${r.lag} 天前`
  return `每天 ${r.time} 后应包含${day}的数据${by}`
}

/** How a readiness setting reads in a list. */
export function readinessLabel(r: Readiness | undefined): string {
  if (!r || !r.wait) return '不等待数据'
  return `等待数据就绪，最多 ${r.maxHours} 小时，超时${r.onTimeout === 'skip' ? '跳过本次' : '仍发送'}`
}

/** A run still to come that reads a dataset. */
export interface PendingRun {
  kind: string
  id: string
  name: string
  owner: string
  next: string
  whenLate: 'SEND' | 'WAIT_THEN_SEND' | 'WAIT_THEN_SKIP'
  waitUntil: string | null
}

/** What a dataset's delay affects, as far as the caller may see. */
export interface DelayImpact {
  pendingGraph?: import('./impact').ImpactNetwork
  dataset: DatasetFreshness
  complete: boolean
  metrics: { key: string; name: string }[]
  dashboards: { key: string; name: string }[]
  runs: PendingRun[]
}

/** What a run does when its data is still late at its time. */
export function whenLateText(r: Pick<PendingRun, 'whenLate' | 'waitUntil'>): string {
  if (r.whenLate === 'SEND') return '不等待，按现有数据发送'
  const after = r.whenLate === 'WAIT_THEN_SKIP' ? '跳过本次' : '注明后发送'
  return `最晚等到 ${formatTime(r.waitUntil).slice(5)}，之后${after}`
}

/** The call a data pipeline makes when it has loaded new data. */
export function notifyCommand(origin: string, dataset: string): string {
  return `curl -X POST -H "Authorization: Bearer <令牌>" ${origin}/api/v1/freshness/datasets/${dataset}/updated`
}
