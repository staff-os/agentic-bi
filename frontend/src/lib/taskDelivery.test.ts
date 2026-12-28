import { describe, it, expect, vi, afterEach } from 'vitest'
import { backlogAge, readDelivery, rate } from './taskDelivery'
afterEach(() => {
  vi.unstubAllGlobals()
})
describe('运行诊断中的任务与投递', () => {
  it('没有到期样本时不能显示百分比，也不能把未知延迟记作 0 秒', () => {
    expect(rate(0, 0)).toBe('—')
    expect(rate(0, 2)).toBe('0%')
    expect(rate(2, 3)).toBe('66.7%')
    expect(backlogAge(null)).toBe('—')
    expect(backlogAge(0)).toBe('0 秒')
    expect(backlogAge(77)).toBe('1 分钟')
    expect(backlogAge(3670)).toBe('1 小时 1 分钟')
  })
  it('只按窗口请求租户内摘要，旧请求可取消', async () => {
    const get = vi.fn<typeof fetch>().mockResolvedValue(new Response('{"hours":72}'))
    vi.stubGlobal('fetch', get)
    const ctrl = new AbortController()
    await readDelivery(72, ctrl.signal)
    expect(get.mock.calls[0]?.[0]).toBe('/api/v1/diagnostics/delivery?hours=72')
    expect(get.mock.calls[0]?.[1]?.signal).toBe(ctrl.signal)
    expect(get.mock.calls[0]?.[1]?.cache).toBe('no-store')
  })
})
