import { act, createElement, useLayoutEffect } from 'react'
import { createRoot } from 'react-dom/client'
import { expect, it, vi } from 'vitest'
import { useNarrow } from './useNarrow'

it('登录期间首屏提交早于监听器注册时仍能发现窄屏，并响应后续旋转', async () => {
  const media = Object.assign(new EventTarget(), { matches: false })
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.stubGlobal('matchMedia', () => media)
  const host = document.createElement('div')
  const root = createRoot(host)
  function Navigation() {
    const mobile = useNarrow(760)
    useLayoutEffect(() => {
      media.matches = true
      media.dispatchEvent(new Event('change'))
    }, [])
    return createElement('span', null, mobile ? '抽屉' : '侧栏')
  }
  try {
    await act(async () => {
      root.render(createElement(Navigation))
    })
    expect(host.textContent).toBe('抽屉')
    await act(async () => {
      media.matches = false
      media.dispatchEvent(new Event('change'))
    })
    expect(host.textContent).toBe('侧栏')
  } finally {
    await act(async () => root.unmount())
    vi.unstubAllGlobals()
  }
})
