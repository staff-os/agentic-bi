import { useRef } from 'react'
import { api } from './api'
import type { Widget } from './dashboard'
import type { AlertSpec } from './monitor'

export type AnswerSource = { sessionId: string; seq: number }

const explanations: Record<string, string> = {
  PROJECTION_LOST: '临时计算不能替换为原指标',
  GROUP_CHANGED: '分组不同',
  FILTER_CHANGED: '筛选条件不同',
  PERIOD_CHANGED: '时间或对比周期不同',
  CALIBER_CHANGED: '不能保留指定口径',
  ORDER_LOST: '无法保持排名或行数限制',
  METRIC_CHANGED: '指标不同',
  UNSUPPORTED_SOURCE: '无法完整保留原查询',
  QUERY_CHANGED: '查询与原回答不同',
}

/** 对同一草稿的网络重试复用凭证，变更条件后必须再次核对。 */
export function useAnswerReuse(source: AnswerSource | undefined) {
  const last = useRef<{ key: string; previewId: string } | null>(null)
  return async (action: 'CREATE_ALERT' | 'ADD_WIDGET', candidate: Widget | AlertSpec) => {
    if (!source) return undefined
    const key = JSON.stringify([source.sessionId, source.seq, action, candidate])
    if (last.current?.key === key) return last.current.previewId
    const verdict = await api.previewReuse(source, action, candidate)
    if (verdict.decision !== 'EXACT' || !verdict.previewId) {
      const reason = verdict.reasons
        .map((x) => explanations[x])
        .filter(Boolean)
        .join('、')
      throw new Error((reason || '无法完整保留原口径') + '，请核对原回答或另行新建。')
    }
    last.current = { key, previewId: verdict.previewId }
    return verdict.previewId
  }
}
