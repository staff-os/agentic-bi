import { describe, expect, it } from 'vitest'
import { comparison, percent } from './operationDesk'
describe('运营指标', () => {
  it('无分母显示未知，样本极端比例不能四舍五入为全部通过', () => {
    expect(percent(0, 0)).toBe('—')
    expect(percent(0, 15)).toBe('0%')
    expect(percent(1, 9000)).toBe('<0.1%')
    expect(percent(9999, 10000)).toBe('>99.9%')
  })
  it('以两期各自的到期数为分母', () => {
    expect(comparison(95, 100, 16, 20)).toContain('+15 个百分点')
    expect(comparison(95, 100, 0, 0)).toBe('无可比数据')
  })
})
