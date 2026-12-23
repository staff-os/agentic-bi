import type { MailStatus, ReportBasis, ReportPeriod } from './api'
import { commonRoutes, enterpriseChannels, type ChannelKey, type Recipient } from './monitor'

/** Scheduled reports: where they go, how each channel did, and links to the full text. */

export const DELIVERY_STATE: Record<string, string> = {
  PENDING: '等待投递',
  SENT: '已发送',
  FAILED: '失败',
  SENDING: '发送中',
  RETRY: '等待重试',
  WITHHELD: '审查未通过',
  DELIVERED: '已入队',
  RUNNING: '生成中',
  SKIPPED: '已跳过',
}

const ORDER = ['email', ...Object.keys(enterpriseChannels)]

/** A channel's name, whether it comes from a schedule (wecom) or the outbox (WECOM). */
export function channelLabel(channel: string): string {
  const key = channel.toLowerCase()
  if (key === 'email') return '邮件'
  return key in enterpriseChannels
    ? enterpriseChannels[key as keyof typeof enterpriseChannels]
    : channel
}

export interface ChannelDelivery {
  channel: string
  label: string
  summary: string
  failed: boolean
  messages: MailStatus[]
}

/** One entry per channel for the messages of a run, e.g. 企业微信 · 已发送 2 · 失败 1. */
export function byChannel(messages: MailStatus[]): ChannelDelivery[] {
  const keys = [...new Set(messages.map((m) => m.channel))].sort(
    (a, b) => ORDER.indexOf(a.toLowerCase()) - ORDER.indexOf(b.toLowerCase()),
  )
  return keys.map((channel) => {
    const own = messages.filter((m) => m.channel === channel)
    const states = [...new Set(own.map((m) => m.state))]
    return {
      channel,
      label: channelLabel(channel),
      summary: states
        .map((s) => `${DELIVERY_STATE[s] ?? s} ${String(own.filter((m) => m.state === s).length)}`)
        .join(' · '),
      failed: states.includes('FAILED'),
      messages: own,
    }
  })
}

/** Why the chosen channels cannot be used, or null. */
export function targetProblem(
  channels: ChannelKey[],
  members: string[],
  people: Recipient[],
  basis: ReportBasis = 'owner',
): string | null {
  if (channels.length === 0) return '请至少选择一个投递渠道'
  if (basis === 'recipient') {
    if (members.length === 0) return '请选择接收人'
    const noMail = channels.includes('email')
      ? members.filter((m) => !people.find((p) => p.user === m)?.email)
      : []
    if (noMail.length > 0) return `${noMail.join('、')} 没有邮箱，请调整接收人或渠道`
  }
  const enterprise = channels.filter((c) => c in enterpriseChannels)
  if (enterprise.length === 0) return null
  if (members.length === 0) return '请选择企业消息接收人'
  const usable: string[] = commonRoutes(members, people)
  const missing = enterprise.filter((c) => !usable.includes(c))
  return missing.length
    ? `部分接收人未绑定${missing.map(channelLabel).join('、')}，请调整接收人或渠道`
    : null
}

/** What to tell the reviewer after a decision, by the state the server answered. */
export function decisionText(state: string): string {
  if (state === 'DELIVERED') return '已通过校验，报告已入队'
  if (state === 'WITHHELD') return '再次校验未通过，已生成新的复核记录'
  if (state === 'RUNNING') return '已批准，正在重新生成'
  return '已驳回，报告未发送'
}

/** The report a page address asks for: `…?report=rep_x`, as sent in enterprise messages. */
export function reportTarget(search: string): string | null {
  return new URLSearchParams(search).get('report') || null
}

/** What each kind of report covers and compares with. */
export const REPORT_PERIODS: Record<ReportPeriod, { name: string; covers: string }> = {
  day: { name: '日报', covers: '统计昨天，与上周同一天比较' },
  week: { name: '周报', covers: '统计上周，与前一周比较' },
  month: { name: '月报', covers: '统计上月，与再上一个月比较' },
}

const WEEKDAYS: Record<string, string> = {
  MON: '一',
  TUE: '二',
  WED: '三',
  THU: '四',
  FRI: '五',
  SAT: '六',
  SUN: '日',
}

/** The cron expression of a report: every day, on a weekday, or on a day of the month. */
export function reportCron(period: ReportPeriod, day: string, time: string): string {
  const [h, m] = time.split(':')
  const at = `0 ${String(Number(m))} ${String(Number(h))}`
  if (period === 'day') return `${at} * * *`
  return period === 'month' ? `${at} ${day} * *` : `${at} * * ${day}`
}

/** When a report is sent, e.g. 每周一 09:00; empty for a cron this page does not write. */
export function reportCadence(cron: string): string {
  const [, m, h, date, , weekday] = cron.split(' ')
  if (!/^\d+$/.test(m ?? '') || !/^\d+$/.test(h ?? '')) return ''
  const time = `${(h ?? '').padStart(2, '0')}:${(m ?? '').padStart(2, '0')}`
  if (weekday && weekday in WEEKDAYS) return `每周${WEEKDAYS[weekday] ?? ''} ${time}`
  if (weekday !== '*') return ''
  if (date === '*') return `每天 ${time}`
  return /^\d+$/.test(date ?? '') ? `每月 ${date ?? ''} 日 ${time}` : ''
}
