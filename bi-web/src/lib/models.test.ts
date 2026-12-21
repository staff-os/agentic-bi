import { describe, expect, it } from 'vitest'
import { defaultLabel, connection, type ManagedModel } from './models'
import { messageBody } from './conversation'

describe('模型选择', () => {
  const models = [
    { id: 'm1', name: '问数助理' },
    { id: 'rules', name: '规则引擎' },
  ]
  const routing = { query: 'm1', analysis: 'rules', fallback: 'rules' }
  it('系统默认按场景展示，手动选择只发送标识', () => {
    expect(defaultLabel(null)).toBe('系统默认')
    expect(defaultLabel({ routing, models })).toBe('问数 问数助理 / 归因 规则引擎')
    expect(defaultLabel({ routing: { ...routing, analysis: 'm1' }, models })).toBe(
      '默认 · 问数助理',
    )
    expect(defaultLabel({ routing, models: [] })).toContain('规则引擎')
    expect(messageBody('上周GMV', { modelId: 'm1', datasets: ['ds_trade'] })).toEqual({
      text: '上周GMV',
      modelId: 'm1',
      datasets: ['ds_trade'],
    })
    expect(messageBody('上周GMV', { modelId: '' })).toEqual({ text: '上周GMV' })
  })
  it('停用和测试不会把密钥占位符及统计数据写回模型', () => {
    const model: ManagedModel = {
      id: 'm1',
      name: '分析',
      provider: 'Custom',
      url: 'https://example.com/v1',
      model: 'm',
      enabled: true,
      timeout: 25,
      hasKey: true,
      usage: { calls: 1, tokens: 50, reported: 1, elapsedMs: 25, failures: 0 },
    }
    expect(Object.keys(connection(model)).sort()).toEqual([
      'enabled',
      'model',
      'name',
      'provider',
      'timeout',
      'url',
    ])
  })
})
