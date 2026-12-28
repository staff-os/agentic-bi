import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { call } from '../../lib/api'
import { money, coverage, setModelPrice, type ModelVersionRow } from '../../lib/modelOperations'
import { ModelOperations } from './ModelOperations'

vi.mock('../../lib/api', () => ({ call: vi.fn() }))
const version: ModelVersionRow = {
  name: '问数助理',
  current: true,
  origin: 'TENANT',
  price: null,
  versionKey: 'abc123456789',
  stats: {
    calls: 4,
    failures: 0,
    timeouts: 1,
    limited: 0,
    invalid: 2,
    rejected: 0,
    retries: 1,
    fallbacks: 1,
    backups: 0,
    reported: 2,
    tokens: 32,
    priced: 1,
    cost: 0.00014,
    operations: 2,
    delivered: 1,
    perDelivery: null,
    averageMs: 350,
    purposes: { QUERY: 4 },
  },
}
const report = {
  from: '2026-01-01T00:00:00Z',
  until: '2026-01-02T00:00:00Z',
  hours: 24,
  summary: version.stats,
  versions: [version],
}
beforeEach(() => vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true))
afterEach(() => {
  vi.resetAllMocks()
  vi.unstubAllGlobals()
})

it('区分未知、空样本与已确认零价，提交版本和价格修订号', async () => {
  expect(money(0)).toBe('¥0.00')
  expect(money(null)).toBe('未知')
  expect(coverage(0, 0)).toBe('—')
  expect(coverage(0, 5)).toBe('0 / 5')
  await setModelPrice(version, 2, 10)
  expect(call).toHaveBeenCalledWith('/api/v1/diagnostics/models/prices', {
    method: 'PUT',
    body: JSON.stringify({
      versionKey: version.versionKey,
      revision: 0,
      inputRate: 2,
      outputRate: 10,
    }),
  })
})
it('同时呈现估价覆盖、无效输出和成本缺口，刷新失败清空旧结果', async () => {
  const rootElement = document.createElement('div')
  const root = createRoot(rootElement)
  vi.mocked(call).mockResolvedValueOnce(report).mockRejectedValueOnce(new Error('no details'))
  try {
    await act(async () => root.render(<ModelOperations hours={24} revision={0} />))
    const summary = rootElement.querySelector('section[aria-label="模型运行与成本"]')
    expect(summary?.textContent).toContain('已覆盖部分估价¥0.00014')
    expect(summary?.textContent).toContain('输出无效 / 调用2 / 4')
    expect(summary?.textContent).toContain('每次有效交付估价未知')
    expect(rootElement.querySelector('tbody')?.textContent).toContain('设置单价')
    await act(async () => root.render(<ModelOperations hours={72} revision={1} />))
    expect(rootElement.textContent).not.toContain(version.name)
    expect(rootElement.textContent).toContain('无法加载')
  } finally {
    act(() => root.unmount())
  }
})
