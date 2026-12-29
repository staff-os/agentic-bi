import { act, StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, expect, it, vi } from 'vitest'
import { api, ApiError } from '../../lib/api'
import type { ModelOptions } from '../../lib/models'
import { useModelOptions } from './useModelOptions'

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

const rules: ModelOptions = {
  models: [{ id: 'rules', name: '规则引擎' }],
  routing: { query: 'rules', analysis: 'rules', fallback: 'rules' },
}

function setup() {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  const root = createRoot(document.createElement('div'))
  let view: ReturnType<typeof useModelOptions>
  function Probe({ enabled }: { enabled: boolean }) {
    view = useModelOptions(enabled)
    return null
  }
  const render = (enabled: boolean) =>
    act(async () =>
      root.render(
        <StrictMode>
          <Probe enabled={enabled} />
        </StrictMode>,
      ),
    )
  const focus = () => window.dispatchEvent(new Event('focus'))
  return { render, focus, read: () => view, close: () => act(() => root.unmount()) }
}

it('只合并正在读取的模型列表，文件模式下不请求，重新启用时查询最新选项', async () => {
  const { render, focus, read, close } = setup()
  const options = vi.spyOn(api.models, 'options').mockResolvedValue(rules)
  try {
    await render(true)
    expect(options).toHaveBeenCalledTimes(1)
    await act(async () => {
      focus()
      read().refresh()
      focus()
    })
    expect(options).toHaveBeenCalledTimes(2)
    await render(false)
    focus()
    expect(options).toHaveBeenCalledTimes(2)
    expect(read().models).toBeNull()
    await render(true)
    expect(options).toHaveBeenCalledTimes(3)
    expect(read().models).toBe(rules)
  } finally {
    close()
  }
  focus()
  expect(options).toHaveBeenCalledTimes(3)
})

it('限流、冲突或断网不会增加请求，指定模型校验失败后只采用更新的选项', async () => {
  const { render, read, close } = setup()
  let finish = () => {}
  const options = vi
    .spyOn(api.models, 'options')
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = () => resolve({ ...rules, models: [] })
        }),
    )
    .mockResolvedValue(rules)
  try {
    await render(true)
    const invalid = new ApiError(400, 'INVALID_REQUEST', '模型不可用')
    read().onRejected(new ApiError(429, 'RATE_LIMITED', '请求过多'), 'remote')
    read().onRejected(new ApiError(409, 'CONFLICT', '冲突'), 'remote')
    read().onRejected(new Error('断网'), 'remote')
    read().onRejected(invalid, 'rules')
    read().onRejected(invalid, '')
    expect(options).toHaveBeenCalledTimes(1)
    await act(async () => read().onRejected(invalid, 'remote'))
    expect(options).toHaveBeenCalledTimes(2)
    await act(async () => finish())
    expect(read().models).toBe(rules)
  } finally {
    close()
  }
})
