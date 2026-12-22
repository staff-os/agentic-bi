import { describe, expect, it } from 'vitest'
import {
  answerExtras,
  bubbleText,
  choiceFor,
  clarifyOptions,
  followUpText,
  messageBody,
  reasonLabel,
  shortTime,
  REASONS,
  turnContext,
} from './conversation'
import type { SessionEvent } from './types'

const ev = (seq: number, type: string, payload: Record<string, unknown> = {}): SessionEvent => ({
  sessionId: 's',
  seq,
  type,
  payload,
  at: '2026-12-15T10:00:00Z',
})

describe('answers', () => {
  it('reads chips, follow-up, suggestions and the standalone question', () => {
    const x = answerExtras({
      conditions: [{ kind: 'metric', label: 'GMV', remove: null }, 'junk', null, { kind: 'x' }],
      followUp: { inherited: ['GMV', 1], changed: ['大区：华南'], removed: 'no' },
      suggestions: ['华南各省份呢', 3],
      standalone: '上周华南的GMV',
    })
    expect(x.conditions).toEqual([{ kind: 'metric', label: 'GMV', remove: null }])
    expect(x.followUp).toEqual({ inherited: ['GMV'], changed: ['大区：华南'], removed: [] })
    expect(x.suggestions).toEqual(['华南各省份呢'])
    expect(x.standalone).toBe('上周华南的GMV')
    expect(answerExtras({ standalone: '' })).toEqual({
      conditions: [],
      followUp: null,
      suggestions: [],
      standalone: null,
      empty: false,
    })
    expect(answerExtras({ empty: true }).empty).toBe(true)
  })

  it('says what a follow-up kept and changed', () => {
    expect(
      followUpText({
        inherited: ['GMV', '上周'],
        changed: ['大区：华南'],
        removed: ['按大区拆分'],
      }),
    ).toBe('沿用上一问：GMV、上周 · 本次：大区：华南 · 去掉：按大区拆分')
    expect(followUpText({ inherited: [], changed: [], removed: [] })).toBe('')
  })
})

describe('clarifications', () => {
  it('sends the original words with the choice', () => {
    const p = {
      kind: 'append',
      text: '那华南呢',
      original: '那华南呢',
      options: [{ label: '订单数', value: '订单数' }, { label: 1 }, 7],
    }
    const options = clarifyOptions(p)
    expect(options).toEqual([{ label: '订单数', value: '订单数' }])
    expect(choiceFor(p, options[0] ?? { label: '', value: '' })).toEqual({
      text: '那华南呢',
      choice: { kind: 'append', text: '那华南呢', value: '订单数', label: '订单数' },
    })
  })

  it('still reads older events with whole questions', () => {
    const old = { options: ['上周的GMV'] }
    expect(clarifyOptions(old)).toEqual([{ label: '上周的GMV', value: '上周的GMV' }])
    expect(choiceFor(old, { label: '上周的GMV', value: '上周的GMV' })).toEqual({
      text: '上周的GMV',
    })
    expect(clarifyOptions({})).toEqual([])
  })
})

describe('turns', () => {
  it('links answers to the message they answer', () => {
    const events = [
      ev(1, 'user_message', { text: '上周各大区GMV' }),
      ev(2, 'answer'),
      ev(3, 'user_message', { text: '那华南呢', fresh: true }),
      ev(4, 'clarification'),
      ev(5, 'user_message', { text: 9 }),
      ev(6, 'answer'),
    ]
    const ctx = turnContext(events)
    expect(ctx.get(2)).toEqual({ asked: '上周各大区GMV', fresh: false })
    expect(ctx.get(4)).toEqual({ asked: '那华南呢', fresh: true })
    expect(ctx.get(6)).toEqual({ asked: '', fresh: false })
    expect(ctx.has(1)).toBe(false)
  })

  it('shows choices and fresh asks in the bubble', () => {
    expect(bubbleText({ text: '那华南呢', choice: '订单数', fresh: true })).toBe(
      '那华南呢（选择：订单数）（不沿用上文）',
    )
    expect(bubbleText({})).toBe('')
  })

  it('builds message bodies', () => {
    expect(messageBody('x')).toEqual({ text: 'x' })
    const choice = { kind: 'replace', text: 'a', value: 'b', label: 'b' }
    expect(messageBody('x', { fresh: true, choice })).toEqual({ text: 'x', fresh: true, choice })
    expect(messageBody('x', { datasets: [] })).toEqual({ text: 'x' })
    expect(messageBody('x', { datasets: ['ds_trade'] })).toEqual({
      text: 'x',
      datasets: ['ds_trade'],
    })
  })
})

describe('feedback', () => {
  it('names reasons', () => {
    expect(REASONS.map((r) => r.value)).toEqual(['metric', 'filter', 'time', 'number', 'other'])
    expect(reasonLabel('time')).toBe('时间不对')
    expect(reasonLabel(null)).toBe('—')
  })
})

describe('times', () => {
  it('shows times in the local zone', () => {
    const d = new Date(2026, 11, 16, 20, 5)
    expect(shortTime(d.toISOString())).toBe('12-16 20:05')
    expect(shortTime('soon')).toBe('soon')
  })
})
