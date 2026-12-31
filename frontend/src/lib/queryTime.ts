import type { SemanticQuery } from './dashboard'
import type { QueryResult, SessionEvent } from './types'

/** 保留用户原始问题，只有跨入口复用时优先读取引擎实际采用的查询。 */
export function effectiveQuery(payload: SessionEvent['payload'] | undefined) {
  // 对象计划依赖专用语义视图，普通查询无法重放其归属条件。
  if (payload?.source === 'ontology') return undefined
  return (payload?.effectiveQuery ?? payload?.query) as SemanticQuery | undefined
}

const DEFAULT_TIME = '默认时间：'

/** 数字旁的日期只从本次取数血缘获得，前端不根据本机日期猜测实际执行区间。 */
export function resultTime(result: QueryResult, file = false) {
  const reason = result.warnings.find((text) => text.startsWith(DEFAULT_TIME))
  const period = result.lineage.resolvedTime
  let dates = ''
  if (period) {
    dates =
      period.start === period.end && reason?.startsWith('默认时间：最新可用快照')
        ? `快照日 ${period.start}`
        : `本期 ${period.start} 至 ${period.end}`
  } else if (file) dates = '不限日期'
  return [dates, reason].filter(Boolean).join(' · ')
}

/** 默认时间依据已随实际日期展示，其他取数提示原样保留。 */
export function remainingWarnings(result: QueryResult) {
  return result.warnings.filter((text) => !text.startsWith(DEFAULT_TIME))
}
