import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { DeliveryTracker } from '../../lib/diagnostics'
import { groupTurns } from '../../lib/workspace'
import { DeliveryMarker, operationOf } from './DeliveryMarker'

const id = '00000000-0000-4000-8000-1234567890ab'
const event = (type: string, seq: number) => ({
  type,
  seq,
  operationId: id,
  at: '',
  sessionId: 's',
  payload: {},
})
const responses = [event('user_message', 1), event('answer', 2), event('turn_done', 3)]
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.useFakeTimers()
})
afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('隐藏页面收到回答只确认接收，回到前台并绘制后才确认显示', () => {
  const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')
  const tracker = new DeliveryTracker()
  const paint = vi.spyOn(tracker, 'paint')
  const root = createRoot(document.createElement('div'))
  tracker.start()(id)
  const render = (count: number) => {
    const turn = groupTurns(responses.slice(0, count))[0]
    if (!turn) throw new Error('缺少回复轮次')
    act(() => root.render(<DeliveryMarker turn={turn} tracker={tracker} />))
    act(() => {
      vi.advanceTimersByTime(100)
    })
  }
  try {
    render(1)
    render(3)
    expect(paint).not.toHaveBeenCalled()
    visibility.mockReturnValue('visible')
    document.dispatchEvent(new Event('visibilitychange'))
    act(() => {
      vi.advanceTimersByTime(100)
    })
    expect(paint).toHaveBeenCalledExactlyOnceWith(id, true, true)
  } finally {
    act(() => root.unmount())
  }
})

it('已完成轮次不被迟到的口径沉淀建议改写编号', () => {
  const turn = groupTurns([
    ...responses,
    { ...event('settlement_proposed', 4), operationId: 'other' },
  ])[0]
  if (!turn) throw new Error('缺少回复轮次')
  expect(operationOf(turn)).toBe(id)
})
