import { describe, expect, it } from 'vitest'
import { credibilityLabel, formatCell } from './format'
import { SseParser } from './sse'

describe('SseParser', () => {
  it('parses events split across chunks', () => {
    const p = new SseParser()
    expect(p.push('id:1\nevent:answer\nda')).toEqual([])
    expect(p.push('ta:{"a":1}\n\nid:2\nevent:turn_done\ndata:{}\n\n')).toEqual([
      { id: '1', event: 'answer', data: '{"a":1}' },
      { id: '2', event: 'turn_done', data: '{}' },
    ])
  })

  it('joins multi-line data, ignores comments and CRLF', () => {
    const p = new SseParser()
    expect(p.push(': keep-alive\r\n\r\ndata: a\r\ndata: b\r\n\r\n')).toEqual([
      { id: undefined, event: 'message', data: 'a\nb' },
    ])
  })

  it('ignores blocks without data', () => {
    expect(new SseParser().push('event:x\n\n')).toEqual([])
  })
})

describe('formatCell', () => {
  const col = (name: string, extra: object = {}) => ({
    name,
    role: 'metric',
    label: name,
    ...extra,
  })
  it('formats by unit and format', () => {
    expect(formatCell(123456, col('gmv', { unit: 'CNY' }))).toBe('¥12.35万')
    expect(formatCell(12.5, col('gmv', { format: 'currency' }))).toBe('¥12.50')
    expect(formatCell(0.0312, col('pay_cvr', { format: 'percent' }))).toBe('3.12%')
    expect(formatCell(-0.1, col('gmv_wow'))).toBe('-10.00%')
    const diff = (value: number, extra: object = {}) =>
      formatCell(value, col('x_wow_diff', { role: 'compare', ...extra }))
    expect(diff(0.002)).toBe('+0.20pp')
    expect(diff(-0.011, { format: 'percent' })).toBe('-1.10pp')
    expect(diff(5.2, { format: 'currency' })).toBe('+¥5.20')
    expect(diff(-3, { format: 'number' })).toBe('-3')
    expect(formatCell(1200, col('order_cnt'))).toBe('1,200')
    expect(formatCell(1.234, col('x'))).toBe('1.23')
    expect(formatCell(null, col('x'))).toBe('—')
    expect(formatCell('华东', col('area'))).toBe('华东')
  })
  it('区分很接近的小比例，并保留符号和非零边界', () => {
    const pct = (value: number) => formatCell(value, col('ratio', { format: 'percent' }))
    expect(pct(9 / 80000)).toBe('0.0113%')
    expect(pct(14 / 209000)).toBe('0.0067%')
    expect(pct(-0.000197)).toBe('-0.0197%')
    expect(pct(0.00000012)).toBe('0.000012%')
    expect(pct(1e-10)).toBe('<0.000001%')
    expect(pct(-1e-10)).toBe('>-0.000001%')
    expect(pct(0)).toBe('0.00%')
    expect(pct(0.001)).toBe('0.10%')
  })
  it('labels credibility', () => {
    expect(credibilityLabel('HIGH')).toBe('高')
    expect(credibilityLabel('MEDIUM')).toBe('中')
    expect(credibilityLabel('LOW')).toBe('低')
  })
})
