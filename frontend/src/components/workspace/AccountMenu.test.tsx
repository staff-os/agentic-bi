import { act, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { roleSummary } from '../../lib/accounts'
import { ActionMenu } from '../ui/ActionMenu'
import { AccountMenu } from './AccountMenu'

let host: HTMLDivElement
let root: Root

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  host = document.createElement('div')
  document.body.append(host)
  root = createRoot(host)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
})

const show = (node: ReactNode) => act(() => root.render(node))
/** What a screen reader calls the button: its label, or its text without decoration. */
const nameOf = (b: HTMLButtonElement) => {
  const text = b.cloneNode(true) as HTMLButtonElement
  for (const el of text.querySelectorAll('[aria-hidden=true]')) el.remove()
  return b.getAttribute('aria-label') ?? text.textContent
}
const button = (name: string) =>
  [...host.querySelectorAll('button')].find((b) => nameOf(b) === name)
const click = (name: string) => act(() => button(name)?.click())
const press = (key: string) => {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true })
  act(() => void (document.activeElement ?? document).dispatchEvent(event))
  return event
}

describe('账户菜单', () => {
  const account = { name: '王敏', theme: 'light' as const, onSignOut: vi.fn() }

  it('直接选择主题，并标出当前主题', () => {
    const onTheme = vi.fn()
    show(<AccountMenu {...account} onTheme={onTheme} />)
    click('账户：王敏')
    expect(button('浅色')?.getAttribute('aria-pressed')).toBe('true')
    click('企业蓝')
    expect(onTheme).toHaveBeenCalledWith('blue-nssa')
  })

  it('没有本地密码的账号不显示修改密码', () => {
    show(<AccountMenu {...account} onTheme={vi.fn()} />)
    click('账户：王敏')
    expect(button('修改密码')).toBeUndefined()
    expect(button('退出登录')).toBeDefined()
  })

  it('Esc 先关闭菜单并交还焦点，不同时关闭外层抽屉', () => {
    show(<AccountMenu {...account} onTheme={vi.fn()} />)
    click('账户：王敏')
    expect(press('Escape').defaultPrevented).toBe(true)
    expect(button('退出登录')).toBeUndefined()
    expect(document.activeElement).toBe(button('账户：王敏'))
    expect(press('Escape').defaultPrevented).toBe(false)
  })

  it('仅展示账号名称，收起态弹层同样只显示名称', () => {
    show(<AccountMenu {...account} onTheme={vi.fn()} />)
    const trigger = button('账户：王敏')
    expect(trigger?.getAttribute('title')).toBe('王敏')
    expect(trigger?.querySelector('.user')?.textContent).toBe('王敏')

    show(<AccountMenu {...account} onTheme={vi.fn()} collapsed />)
    click('账户：王敏')
    expect(host.querySelector('.popover .user')?.textContent).toBe('王敏')
  })

  it('多个角色时先写权限最大的一个', () => {
    expect(roleSummary(['analyst'])).toBe('分析师')
    expect(roleSummary(['viewer', 'analyst', 'admin'])).toBe('平台管理员等 3 个角色')
    expect(roleSummary([])).toBe('')
  })
})

describe('操作菜单', () => {
  const icon = (() => null) as never

  it('可用方向键选择，执行后关闭', () => {
    const copy = vi.fn()
    const print = vi.fn()
    show(
      <ActionMenu
        label="分享"
        actions={[
          { label: '复制链接', icon, onSelect: copy },
          { label: '打印', icon, onSelect: print },
        ]}
      >
        分享
      </ActionMenu>,
    )
    click('分享')
    expect(document.activeElement?.textContent).toBe('复制链接')
    press('ArrowDown')
    expect(document.activeElement?.textContent).toBe('打印')
    press('ArrowDown')
    expect(document.activeElement?.textContent).toBe('复制链接')
    click('打印')
    expect(print).toHaveBeenCalledOnce()
    expect(copy).not.toHaveBeenCalled()
    expect(host.querySelector('[role=menu]')).toBeNull()
  })

  it('没有可用操作时不显示按钮', () => {
    show(
      <ActionMenu label="更多" actions={[]}>
        更多
      </ActionMenu>,
    )
    expect(host.querySelector('button')).toBeNull()
  })
})
