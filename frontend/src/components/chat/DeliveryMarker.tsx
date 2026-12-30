import { useEffect } from 'react'
import type { DeliveryTracker } from '../../lib/diagnostics'
import type { Turn } from '../../lib/workspace'

export function operationOf(turn: Turn) {
  return (
    turn.replies.findLast((e) => e.operationId && e.type !== 'settlement_proposed')?.operationId ??
    turn.user?.operationId
  )
}

const content = new Set([
  'dialogue',
  'answer',
  'goal_progress',
  'clarification',
  'business_clarification',
  'business_preview',
  'out_of_scope',
  'plan_proposed',
  'report',
  'review',
  'error',
])

// 只有回复树成功提交且页面处于前台，才在下一次绘制后确认显示。
// 历史事件没有本页提交记录，服务端写出和客户端收到也不能替代这次确认。
export function DeliveryMarker({ turn, tracker }: { turn: Turn; tracker: DeliveryTracker }) {
  const id = operationOf(turn)
  const meaningful = !!id && turn.replies.some((e) => e.operationId === id && content.has(e.type))
  const done = !!id && turn.replies.some((e) => e.operationId === id && e.type === 'turn_done')
  useEffect(() => {
    if (!id || (!meaningful && !done) || !tracker.observing(id)) return
    let frame = 0
    const schedule = () => {
      cancelAnimationFrame(frame)
      if (document.visibilityState !== 'visible') return
      frame = requestAnimationFrame(() => {
        frame = requestAnimationFrame(() => {
          if (document.visibilityState === 'visible') {
            tracker.paint(id, done, meaningful)
            document.removeEventListener('visibilitychange', schedule)
          }
        })
      })
    }
    document.addEventListener('visibilitychange', schedule)
    schedule()
    return () => {
      cancelAnimationFrame(frame)
      document.removeEventListener('visibilitychange', schedule)
    }
  }, [tracker, id, meaningful, done])
  return null
}
