import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, expect, it, vi } from 'vitest'
import { api, ApiError } from '../../lib/api'
import { useQuestionFile } from './useQuestionFile'

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('回放时等文件信息确认，忽略旧文件的晚到响应，到期和撤销后都禁止继续提问', async () => {
  vi.useFakeTimers()
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  const file = {
    key: 'second',
    name: '金额表',
    settings: {
      sheet: '',
      columns: 1,
      excluded: 0,
      times: [],
      measures: [],
      timeField: '',
      selections: [],
    },
    rows: 3,
    metrics: ['记录数'],
    dimensions: [],
    expiresAt: new Date(Date.now() + 1000).toISOString(),
  }
  let old = () => {}
  vi.spyOn(api.questionFiles, 'get')
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          old = () => resolve({ ...file, key: 'first', name: '旧表' })
        }),
    )
    .mockResolvedValueOnce(file)
    .mockRejectedValueOnce(
      new ApiError(429, 'RATE_LIMITED', '工作台信息读取过于频繁，请 3 秒后再试'),
    )
    .mockRejectedValueOnce(new ApiError(404, 'NOT_FOUND', '找不到文件'))
  const host = document.createElement('div')
  const root = createRoot(host)
  function Probe({ id }: { id: string }) {
    const { file, notice } = useQuestionFile(id)
    return <span>{file?.name ?? notice}</span>
  }
  try {
    await act(async () => root.render(<Probe id="first" />))
    expect(host.textContent).toContain('正在检查')
    await act(async () => root.render(<Probe id="second" />))
    await act(async () => old())
    expect(host.textContent).toBe('金额表')
    act(() => {
      vi.advanceTimersByTime(1000)
    })
    expect(host.textContent).toContain('文件已过期')
    await act(async () => root.render(<Probe id="limited" />))
    expect(host.textContent).toContain('3 秒后再试')
    await act(async () => root.render(<Probe id="removed" />))
    expect(host.textContent).toContain('不可用')
  } finally {
    act(() => root.unmount())
  }
})
