import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../../lib/api'
import type { SessionHit } from '../../lib/types'
import { Sidebar } from './Sidebar'

const current = { id: 'current', title: '当前会话', createdAt: '2026-01-01' }
const hit = { session: { ...current, id: 'old', title: '去年的销售' } }
let host: HTMLDivElement
let root: Root
let input: HTMLInputElement

beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.spyOn(api, 'searchSessions').mockResolvedValue([])
  host = document.createElement('div')
  document.body.append(host)
  root = createRoot(host)
  act(() =>
    root.render(
      <Sidebar
        page="chat"
        sessions={[current]}
        current={current.id}
        collapsed={false}
        unread={0}
        onSpaceChange={vi.fn()}
        onNavigate={vi.fn()}
        onNewTask={vi.fn()}
        onOpenSession={vi.fn()}
        onSessionChanged={vi.fn()}
        onSessionDeleted={vi.fn()}
        onToggle={vi.fn()}
      />,
    ),
  )
  const box = host.querySelector<HTMLInputElement>('input[type="search"][aria-label="搜索会话"]')
  if (!box) throw new Error('未找到会话搜索框')
  input = box
  input.focus()
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.restoreAllMocks()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function type(text: string) {
  // 原生 setter 模拟用户输入，避免 React 把变化当成程序赋值。
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, text)
  act(() => void input.dispatchEvent(new Event('input', { bubbles: true })))
}

function escape(isComposing = false) {
  const event = new KeyboardEvent('keydown', {
    key: 'Escape',
    isComposing,
    bubbles: true,
    cancelable: true,
  })
  act(() => void input.dispatchEvent(event))
  return event
}

const clearButtons = () =>
  host.querySelectorAll<HTMLButtonElement>('button[aria-label="清空会话搜索"]')
function clickClear() {
  const buttons = clearButtons()
  expect(buttons).toHaveLength(1)
  const clear = buttons.item(0)
  clear.focus()
  act(() => clear.click())
}

const list = () => host.querySelector('nav[aria-label="会话列表"]')?.textContent
const runSearch = () =>
  act(async () => {
    await vi.runOnlyPendingTimersAsync()
  })

describe('会话搜索', () => {
  it('纯空格也可一键清空并交还焦点，不发起搜索', async () => {
    expect(clearButtons()).toHaveLength(0)
    type('  ')
    clickClear()
    expect(input.value).toBe('')
    expect(document.activeElement).toBe(input)
    expect(clearButtons()).toHaveLength(0)
    await runSearch()
    expect(api.searchSessions).not.toHaveBeenCalled()
  })

  it('搜索框为空且输入法刚开始组字时，Esc 不关闭外层抽屉', () => {
    expect(escape(true).defaultPrevented).toBe(true)
    expect(input.value).toBe('')
    expect(escape().defaultPrevented).toBe(false)
  })

  it('输入法组字时保留内容，之后 Esc 先清空再交给抽屉', async () => {
    type('销售')
    // 原生搜索框收到未被阻止的 Esc 会自行清空，jsdom 不执行该默认行为。
    expect(escape(true).defaultPrevented).toBe(true)
    expect(input.value).toBe('销售')
    expect(escape().defaultPrevented).toBe(true)
    expect(input.value).toBe('')
    expect(document.activeElement).toBe(input)
    expect(escape().defaultPrevented).toBe(false)
    await runSearch()
    expect(api.searchSessions).not.toHaveBeenCalled()
  })

  it('清空后重新输入同一关键词，等待新结果时不闪回旧内容', async () => {
    vi.mocked(api.searchSessions).mockResolvedValueOnce([hit])
    type('销售')
    await runSearch()
    expect(list()).toContain(hit.session.title)
    escape()
    expect(list()).toContain(current.title)
    type('销售')
    expect(list()).not.toContain(hit.session.title)
    await runSearch()
    expect(api.searchSessions).toHaveBeenCalledTimes(2)
    expect(host.textContent).toContain('没有找到相关会话')
  })

  it('清空后同词重搜，即使前一次请求更晚返回，也不覆盖新结果', async () => {
    let resolveOld: (hits: SessionHit[]) => void
    const pending = new Promise<SessionHit[]>((resolve) => {
      resolveOld = resolve
    })
    vi.mocked(api.searchSessions).mockReturnValueOnce(pending)
    type('销售')
    await runSearch()
    expect(api.searchSessions).toHaveBeenCalledWith('销售')
    clickClear()
    expect(list()).toContain(current.title)
    expect(document.activeElement).toBe(input)
    type('销售')
    await runSearch()
    expect(host.textContent).toContain('没有找到相关会话')
    await act(async () => resolveOld([hit]))
    expect(list()).not.toContain(hit.session.title)
    expect(host.textContent).toContain('没有找到相关会话')
  })
})
