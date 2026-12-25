import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ErrorBoundary } from './ErrorBoundary'

function Broken({ fail }: { fail: boolean }) {
  if (fail) {
    throw new Error('模拟渲染崩溃')
  }
  return <div data-testid="ok">正常内容</div>
}

describe('ErrorBoundary', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    document.body.innerHTML = ''
  })

  it('渲染正常子组件并在子组件抛错时降级展示且支持 resetKey 恢复', () => {
    vi.spyOn(globalThis.console, 'error').mockImplementation(() => {})
    const host = document.createElement('div')
    document.body.appendChild(host)
    const root = createRoot(host)

    act(() => {
      root.render(
        <ErrorBoundary title="卡片渲染失败" compact resetKey="k1">
          <Broken fail={false} />
        </ErrorBoundary>,
      )
    })
    expect(host.textContent).toContain('正常内容')

    act(() => {
      root.render(
        <ErrorBoundary title="卡片渲染失败" compact resetKey="k1">
          <Broken fail />
        </ErrorBoundary>,
      )
    })
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('卡片渲染失败')
    expect(host.textContent).toContain('模拟渲染崩溃')

    act(() => {
      root.render(
        <ErrorBoundary title="卡片渲染失败" compact resetKey="k2">
          <Broken fail={false} />
        </ErrorBoundary>,
      )
    })
    expect(host.textContent).toContain('正常内容')

    act(() => {
      root.unmount()
    })
  })
})
