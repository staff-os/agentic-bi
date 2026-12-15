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
    expect(formatCell(0.002, col('pay_cvr_wow_diff'))).toBe('+0.20pp')
    expect(formatCell(1200, col('order_cnt'))).toBe('1,200')
    expect(formatCell(1.234, col('x'))).toBe('1.23')
    expect(formatCell(null, col('x'))).toBe('—')
    expect(formatCell('华东', col('area'))).toBe('华东')
  })
  it('labels credibility', () => {
    expect(credibilityLabel('HIGH')).toBe('高')
    expect(credibilityLabel('MEDIUM')).toBe('中')
    expect(credibilityLabel('LOW')).toBe('低')
  })
})
