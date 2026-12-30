import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { SessionEvent } from '../../lib/types'
import { BusinessChoiceCard } from './BusinessChoiceCard'

const container = document.createElement('div')
let root: ReturnType<typeof createRoot>
const submit = vi.fn()
const edit = vi.fn()
const controls = {
  activeSeq: 2,
  original: (seq: number) => (seq === 1 ? '原始问题' : undefined),
  blocked: false,
  submit,
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  document.body.append(container)
  root = createRoot(container)
})
afterEach(() => {
  act(() => root.unmount())
  container.remove()
  vi.clearAllMocks()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function show(type: string, extra: Record<string, unknown> = {}, activeSeq = 2) {
  const event: SessionEvent = {
    sessionId: 's',
    seq: 2,
    at: new Date().toISOString(),
    type,
    payload: {
      originSeq: 1,
      title: '按区域查看回款',
      descriptions: ['按回款发生时间归属'],
      options: [],
      actionable: true,
      expiresAt: new Date(Date.now() + 3000).toISOString(),
      ...extra,
    },
  }
  act(() =>
    root.render(
      <BusinessChoiceCard controls={{ ...controls, activeSeq }} event={event} onRevise={edit} />,
    ),
  )
}
function button(name: string) {
  return Array.from(container.querySelectorAll('button')).find((el) => el.textContent === name)
}

it('点选仅提交本卡片的选项编号，不从显示名称构造计划', () => {
  show('business_clarification', { options: [{ id: 'o2', label: '按发生时' }] })
  expect(button('确认取数')).toBeUndefined()
  act(() => button('按发生时')?.click())
  expect(submit).toHaveBeenCalledWith(2, { action: 'select', option: 'o2' })
})

it('观察时间精度与卡片一致，未指定时不能提交', () => {
  show('business_clarification', { precision: 'TIMESTAMP' })
  const input = container.querySelector('input')
  expect(input?.type).toBe('datetime-local')
  expect(button('核对日期')?.disabled).toBe(true)
  show('business_clarification', { precision: 'DATE' })
  expect(container.querySelector('input')?.type).toBe('date')
  expect(submit).not.toHaveBeenCalled()
})

it('预览可调整或确认，过期后只编辑原问题，不自动取数', () => {
  show('business_preview')
  expect(container.textContent).toContain('按回款发生时间归属')
  expect(button('调整条件')).toBeDefined()
  act(() => button('确认取数')?.click())
  expect(submit).toHaveBeenCalledWith(2, { action: 'confirm' })
  act(() => vi.advanceTimersByTime(3001))
  expect(button('确认取数')).toBeUndefined()
  expect(button('取消')).toBeUndefined()
  act(() => button('编辑原问题')?.click())
  expect(edit).toHaveBeenCalledWith('原始问题')
  expect(submit).toHaveBeenCalledTimes(1)
})

it('历史卡与服务端已撤销的卡都不可执行', () => {
  show('business_preview', {}, 9)
  expect(button('确认取数')).toBeUndefined()
  show('business_preview', { actionable: false })
  expect(button('确认取数')).toBeUndefined()
  expect(submit).not.toHaveBeenCalled()
})
