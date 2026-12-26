/** 可以按租户启用的自动化能力，以及是否达到启用条件。 */
export type Capability = 'DATASET_CHOICE' | 'ALERT_ANALYSIS'
export type AdmissionState = 'OFF' | 'OBSERVING' | 'ENABLED'

export interface Condition {
  key: string
  name: string
  required: string
  current: string
  samples: number
  /** 之后不再出错时还差多少次，不适用时为 0 */
  missing: number
  met: boolean
}

export interface CapabilityView {
  capability: Capability
  state: AdmissionState
  revision: number
  returned: boolean
  actor?: string | null
  changedAt?: string | null
  ready: boolean
  conditions: Condition[]
  recent?: { checked: number; failed: number; window: number; limit: number } | null
}

export interface AdmissionView {
  canManage: boolean
  capabilities: CapabilityView[]
}

export interface AdmissionChange {
  revision: number
  state?: AdmissionState
  revalidate: boolean
  acknowledged: boolean
}

export type EvaluationKind = 'DATASET_BLIND' | 'ATTRIBUTION_CASES' | 'ALERT_REPLAY'

export interface EvaluationDraft {
  kind: EvaluationKind
  reference: string
  total: number
  failed: number
  wrong: number
}

export type Rating = 'ACCURATE' | 'INACCURATE'

export interface RatedAnalysis {
  finding: string
  rating?: Rating | null
}

export const CAPABILITY: Record<
  Capability,
  { name: string; field: string; states: Partial<Record<AdmissionState, [string, string]>> }
> = {
  DATASET_CHOICE: {
    name: '自动选数据集',
    field: '选数据集模式',
    states: {
      OFF: ['关闭', '不判断。问题说不清要用哪份数据时，由用户补充或用 @ 指定。'],
      OBSERVING: ['影子模式', '只在后台统计会选哪份数据，问数结果不变。'],
      ENABLED: ['启用', '只有一份数据能完整回答时直接使用并注明，有几份都能回答时请用户选择。'],
    },
  },
  ALERT_ANALYSIS: {
    name: '告警自动归因',
    field: '自动归因模式',
    states: {
      OBSERVING: ['观察', '由规则创建人自行勾选自动分析，后台统计收件人的评价。'],
      ENABLED: [
        '启用',
        '新建告警规则默认勾选「触发后自动分析原因」，创建人可以取消。已有规则不变。',
      ],
    },
  },
}

export const stateName = (c: Capability, s: AdmissionState) => CAPABILITY[c].states[s]?.[0] ?? s
export const stateHint = (c: Capability, s: AdmissionState) => CAPABILITY[c].states[s]?.[1] ?? ''

/** 「已满足」「未满足，还差 12 次」 */
export function conditionResult(c: Condition): string {
  if (c.met) return '已满足'
  return c.missing > 0 ? `未满足，还差 ${c.missing} 次` : '未满足'
}

/** 切换到这个状态前，用户需要确认已了解的未满足条件数量。 */
export function unmetBefore(v: CapabilityView, next: AdmissionState): number {
  return next === 'ENABLED' && v.state !== 'ENABLED' ? v.conditions.filter((c) => !c.met).length : 0
}

const count = (v: unknown): v is number => typeof v === 'number' && Number.isInteger(v) && v >= 0

/** 读取盲测报告里供登记的汇总数字。题目编号和原因留在本机，不上传。 */
export function readReport(text: string): EvaluationDraft {
  let report: unknown
  try {
    report = JSON.parse(text)
  } catch {
    throw new Error('文件不是盲测脚本生成的 report.json。')
  }
  const source = report as {
    manifest?: { smoke?: boolean; count?: number }
    status?: string
  } | null
  if (
    source?.manifest?.smoke ||
    source?.status === '仅演练' ||
    (source?.manifest?.count ?? 300) < 300
  )
    throw new Error('演练报告不计入准入。')
  const a = (report as { admission?: Record<string, unknown> | null } | null)?.admission
  if (!a) throw new Error('这份报告不能登记。请使用对照自动选数据集的正式报告，演练报告不计入。')
  const { reference, total, failed, wrong } = a
  if (typeof reference !== 'string' || !count(total) || !count(failed) || !count(wrong)) {
    throw new Error('报告中的汇总数字不完整，请重新生成。')
  }
  if (total === 0) throw new Error('这次盲测没有触发自动选用，无法计算准确率。')
  return { kind: 'DATASET_BLIND', reference, total, failed, wrong }
}

/** 手工登记的内容是否可以提交，返回要提示的问题。 */
export function evaluationProblem(reference: string, total: string, failed: string): string | null {
  if (!/^[\w.:/\-\u4e00-\u9fff]{4,80}$/.test(reference))
    return '请填写 4 到 80 个字的材料编号，不含空格。'
  if (!/^[1-9]\d{0,8}$/.test(total)) return '总数请填写大于 0 的整数。'
  if (!/^\d{1,9}$/.test(failed) || Number(failed) > Number(total))
    return '不正确的数量请填写不超过总数的整数。'
  return null
}

export type PracticeSummary = {
  total: number
  correct: number
  wrong: number
  unresolved: number
  clarified: number | null
  picked: number
}
type PracticeSide = {
  questions: number
  counts: Record<string, number>
  clarifications?: number
  dataset_choice: { picked: number }
}
/** 练习只在浏览器本地做对照，不产生登记请求，不保留题目或回复。 */
export function readPractice(text: string): PracticeSummary[] {
  const bad = new Error('请选择自动选数据集对照生成的完整演练报告。')
  let input: unknown
  try {
    input = JSON.parse(text)
  } catch {
    throw bad
  }
  const r = input as {
    manifest?: { smoke?: boolean; count?: number }
    admission?: unknown
    vary?: string
    baseline?: PracticeSide
    enabled?: PracticeSide
  } | null
  const total = r?.manifest?.count
  if (
    !r?.manifest?.smoke ||
    r.admission ||
    r.vary !== 'dataset-choice' ||
    !count(total) ||
    total === 0
  )
    throw bad
  return [r.baseline, r.enabled].map((side) => {
    if (!side || side.questions !== total || !side.counts) throw bad
    const values = Object.values(side.counts)
    const picked = side.dataset_choice?.picked
    if (
      !values.every(count) ||
      values.reduce((a, b) => a + b, 0) !== total ||
      !count(picked) ||
      picked > total
    )
      throw bad
    if (side.clarifications != null && (!count(side.clarifications) || side.clarifications > total))
      throw bad
    return {
      total,
      picked,
      correct: side.counts['正确'] ?? 0,
      wrong: side.counts['错误执行'] ?? 0,
      unresolved: (side.counts['待复核'] ?? 0) + (side.counts['运行失败'] ?? 0),
      clarified: side.clarifications ?? null,
    }
  })
}
