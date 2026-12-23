import { describe, expect, it } from 'vitest'
import type { MailStatus } from './api'
import type { Recipient } from './monitor'
import {
  byChannel,
  channelLabel,
  decisionText,
  reportCadence,
  reportCron,
  reportTarget,
  targetProblem,
} from './reports'

const message = (id: number, channel: string, state: string): MailStatus => ({
  id,
  channel,
  state,
  attempts: 1,
  createdAt: '2026-12-14T01:00:00Z',
})

const people: Recipient[] = [
  { user: 'sam', name: '数据管理员', email: true, routes: ['wecom', 'feishu'] },
  { user: 'bob', name: '华南分析师', email: true, routes: ['wecom'] },
]

describe('weekly report delivery', () => {
  it('sums up each channel in a fixed order', () => {
    const groups = byChannel([
      message(4, 'FEISHU', 'RETRY'),
      message(3, 'WECOM', 'FAILED'),
      message(2, 'WECOM', 'SENT'),
      message(1, 'EMAIL', 'PENDING'),
    ])
    expect(groups.map((g) => `${g.label} · ${g.summary}`)).toEqual([
      '邮件 · 等待投递 1',
      '企业微信 · 失败 1 · 已发送 1',
      '飞书 · 等待重试 1',
    ])
    expect(groups.map((g) => g.failed)).toEqual([false, true, false])
    expect(groups[1]?.messages.map((m) => m.id)).toEqual([3, 2])
    expect(byChannel([])).toEqual([])
  })

  it('names channels from schedules and from the outbox', () => {
    expect(channelLabel('dingtalk')).toBe('钉钉')
    expect(channelLabel('DINGTALK')).toBe('钉钉')
    expect(channelLabel('email')).toBe('邮件')
    expect(channelLabel('SMS')).toBe('SMS')
  })

  it('needs a channel, and members bound to every enterprise channel', () => {
    expect(targetProblem([], [], people)).toBe('请至少选择一个投递渠道')
    expect(targetProblem(['email'], [], people)).toBeNull()
    expect(targetProblem(['email', 'wecom'], [], people)).toBe('请选择企业消息接收人')
    expect(targetProblem(['wecom'], ['sam', 'bob'], people)).toBeNull()
    expect(targetProblem(['wecom', 'feishu'], ['sam', 'bob'], people)).toBe(
      '部分接收人未绑定飞书，请调整接收人或渠道',
    )
  })

  it('needs accounts that every channel reaches when each recipient gets their own', () => {
    const some = [...people, { user: 'eve', name: '新同事', email: false, routes: [] }]
    expect(targetProblem(['email'], [], some, 'recipient')).toBe('请选择接收人')
    expect(targetProblem(['email'], ['bob', 'eve'], some, 'recipient')).toBe(
      'eve 没有邮箱，请调整接收人或渠道',
    )
    expect(targetProblem(['email', 'wecom'], ['sam', 'bob'], some, 'recipient')).toBeNull()
    expect(targetProblem(['wecom'], ['eve'], some, 'recipient')).toContain('未绑定企业微信')
  })

  it('says what became of a review', () => {
    expect(decisionText('RUNNING')).toBe('已批准，正在重新生成')
    expect(decisionText('REJECTED')).toBe('已驳回，报告未发送')
  })

  it('reads the report a link asks for', () => {
    expect(reportTarget('?report=rep_1')).toBe('rep_1')
    expect(reportTarget('?report=')).toBeNull()
    expect(reportTarget('?dashboard=db_1')).toBeNull()
  })
})

describe('how often a report is sent', () => {
  it('writes and reads the schedule of each kind', () => {
    expect(reportCron('day', '', '09:05')).toBe('0 5 9 * * *')
    expect(reportCron('week', 'FRI', '18:30')).toBe('0 30 18 * * FRI')
    expect(reportCron('month', '1', '08:00')).toBe('0 0 8 1 * *')
    expect(reportCadence('0 5 9 * * *')).toBe('每天 09:05')
    expect(reportCadence('0 30 18 * * FRI')).toBe('每周五 18:30')
    expect(reportCadence('0 0 8 1 * *')).toBe('每月 1 日 08:00')
  })

  it('does not guess about schedules written elsewhere', () => {
    expect(reportCadence('0 */5 9 * * *')).toBe('')
    expect(reportCadence('0 0 9 * * MON-FRI')).toBe('')
    expect(reportCadence('0 0 9 L * *')).toBe('')
  })
})
