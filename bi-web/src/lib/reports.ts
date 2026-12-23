import type { MailStatus, ReportBasis } from './api'
import { commonRoutes, enterpriseChannels, type ChannelKey, type Recipient } from './monitor'

/** Weekly reports: where they go, how each channel did, and links to the full text. */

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
  if (state === 'DELIVERED') return '已通过校验，周报已入队'
  if (state === 'WITHHELD') return '再次校验未通过，已生成新的复核记录'
  if (state === 'RUNNING') return '已批准，正在重新生成'
  return '已驳回，周报未发送'
}

/** The report a page address asks for: `…?report=rep_x`, as sent in enterprise messages. */
export function reportTarget(search: string): string | null {
  return new URLSearchParams(search).get('report') || null
}
