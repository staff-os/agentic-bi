import type { Condition } from './conversation'
import { specialMeasure, COMPARE_LABEL, type FilterNode, type SemanticQuery } from './dashboard'
import { DAY_LABEL } from './holidays'
import {
  COMPARES,
  MAX_NAME,
  newAlert,
  newCondition,
  type AlertForm,
  type Compare,
  type Grain,
} from './monitor'
import type { Catalog } from './types'

/** Most dimensions an alert can be limited by; the server refuses more. */
const MAX_WHERE = 5

/** Ranges that are exactly the period an alert checks. */
const CHECKED: Record<string, Grain> = {
  yesterday: 'day',
  last_week: 'week',
  last_month: 'month',
}

/** The check period that comes closest to other ranges. */
const CLOSEST: Record<string, Grain> = {
  today: 'day',
  last_n_days: 'day',
  this_month: 'month',
  last_n_months: 'month',
}

const PERIOD: Record<Grain, string> = { day: '昨天', week: '上周', month: '上月' }

const FILTER_OPS: Record<string, string> = {
  eq: '等于',
  in: '属于',
  ne: '不含',
  not_in: '不含',
  gt: '大于',
  gte: '不小于',
  lt: '小于',
  lte: '不大于',
  between: '介于',
  like: '包含',
}

/** An alert filled in from an answer, and what of the answer it leaves out. */
export interface AnswerAlert {
  form: AlertForm
  /** Conditions of the answer an alert cannot hold, each with why or what happens instead. */
  dropped: string[]
}

/** Whether an answer can become an alert: alerts watch exactly one metric. */
export function canAlertOn(query: SemanticQuery | undefined): query is SemanticQuery {
  return query?.metrics.length === 1 && !!query.time?.range && !specialMeasure(query)
}

/**
 * The alert dialog's fields for an answer's query. Whatever an alert cannot express is listed, so
 * that nobody saves a rule believing it checks more than it does.
 */
export function alertFromAnswer(
  q: SemanticQuery,
  catalog: Catalog,
  chips: Condition[],
  me: string,
): AnswerAlert {
  if (!canAlertOn(q)) throw new Error('告警需要一个可按周期检查的已发布指标，请重新选择口径。')
  const dropped: string[] = []
  const metric = q.metrics[0]?.metric ?? ''
  const metricName = catalog.metrics.find((m) => m.key === metric)?.name ?? metric
  const dim = (key: string) => catalog.dimensions.find((d) => d.key === key)
  const said = (kind: string) => chips.find((c) => c.kind === kind)?.label

  const caliber = q.metrics[0]?.caliber
  if (caliber) dropped.push(`指定口径「${caliber}」：告警使用指标的生效口径`)

  const where: Record<string, string[]> = {}
  for (const leaf of conditionsOf(q.filters)) {
    const values = valuesOf(leaf)
    const known = leaf.field ? dim(leaf.field) : undefined
    // 对单条记录的条件引用原始字段，字段没有显示名称，改用回答里的条件标签。
    const written = filterText(leaf, (key) => dim(key)?.name ?? key)
    const text = leaf.field && !known ? (said('threshold') ?? written) : written
    if (!leaf.field || !known || !values || leaf.field in where) {
      dropped.push(`筛选「${text}」：告警的范围只支持维度等于指定取值`)
    } else if (Object.keys(where).length >= MAX_WHERE) {
      dropped.push(`筛选「${text}」：告警最多 ${MAX_WHERE} 个维度条件`)
    } else {
      where[leaf.field] = values
    }
  }
  if (q.having) {
    dropped.push(
      `数值条件「${said('threshold') ?? '对指标大小的限制'}」：不会自动变成触发条件，需要时请在「条件」中设置阈值`,
    )
  }

  let splitBy = ''
  for (const d of q.dimensions) {
    const key = d.level ?? d.dimension
    const known = dim(key)
    const name = known?.name ?? key
    if (!known) dropped.push(`按「${name}」拆分：告警不支持这个维度`)
    else if (key in where) dropped.push(`按「${name}」拆分：已用作范围条件，不能同时拆分`)
    else if (splitBy) dropped.push(`按「${name}」拆分：告警最多按一个维度拆分`)
    else splitBy = key
  }

  const range = q.time?.range
  const trend = grainOf(q.time?.grain)
  const checked = CHECKED[range?.relative ?? '']
  const grain = checked ?? trend ?? CLOSEST[range?.relative ?? ''] ?? 'week'
  if (range && !checked) {
    const text =
      said('time') ?? ([range.start, range.end].filter(Boolean).join(' 至 ') || '所选时间')
    dropped.push(`时间「${text}」：告警定期检查刚结束的一个周期，已设为检查${PERIOD[grain]}`)
  }
  if (q.time?.grain) {
    dropped.push(`「${said('grain') ?? '趋势'}」：告警每次只判断一个周期，不看整段趋势`)
  }

  const days = q.time?.days
  if (days) {
    dropped.push(`只看${DAY_LABEL[days] ?? days}：告警按完整周期判断，不区分日期类型`)
  }
  const compares = q.time?.compare ?? []
  const compare = compares.find((c): c is Compare => (COMPARES[grain] as string[]).includes(c))
  for (const c of compares.filter((x) => x !== compare)) {
    dropped.push(`对比「${COMPARE_LABEL[c] ?? c}」：不适用于这个检查周期`)
  }
  // 平均值、排名和变化量的计算列只服务于数值条件和前 N 名，已单独列出。
  const shown = (q.derived ?? []).filter(
    (d) => !/^(?:vs_average|rank_top|rank_bottom|delta)\(/.test(d.expr ?? ''),
  )
  if (shown.length > 0) {
    const calc = said('calc')
    dropped.push(`${calc ? `「${calc}」` : '计算列'}：告警只判断指标本身`)
  }
  if (q.options?.rollup === 'detail') {
    dropped.push('「明细」：告警判断汇总后的指标，不逐条检查记录')
  }
  if (q.limit !== undefined && q.dimensions.length > 0) {
    dropped.push(`「${said('top') ?? `前 ${q.limit} 行`}」：告警会判断拆分出的每个取值，最多 20 个`)
  }

  const scope = Object.values(where).flat().slice(0, 3).join('、')
  const split = splitBy ? `·按${dim(splitBy)?.name ?? splitBy}` : ''
  return {
    form: {
      ...newAlert(metric, me),
      name: `${scope}${metricName}${split}告警`.slice(0, MAX_NAME),
      grain,
      conditions: [{ ...newCondition(grain), ...(compare ? { compare } : {}) }],
      where,
      splitBy,
    },
    dropped,
  }
}

function grainOf(grain: string | undefined): Grain | undefined {
  return grain === 'day' || grain === 'week' || grain === 'month' ? grain : undefined
}

/** The conditions that must all hold; an "or" stays one condition. */
function conditionsOf(node: FilterNode | undefined): FilterNode[] {
  if (!node) return []
  return node.and ? node.and.flatMap(conditionsOf) : [node]
}

/** The values a condition allows, or null when it is not a plain "is one of". */
function valuesOf(leaf: FilterNode): string[] | null {
  if (leaf.op !== 'eq' && leaf.op !== 'in') return null
  const values = (Array.isArray(leaf.value) ? leaf.value : [leaf.value]).filter(
    (v) => v !== undefined && v !== null,
  )
  return values.length > 0 ? values.map(String) : null
}

function filterText(node: FilterNode, name: (key: string) => string): string {
  if (node.or) return node.or.map((n) => filterText(n, name)).join(' 或 ')
  if (node.and) return node.and.map((n) => filterText(n, name)).join(' 且 ')
  const field = name(node.field ?? '')
  if (node.op === 'is_null') return `${field}${node.value === false ? '不为空' : '为空'}`
  const value = (Array.isArray(node.value) ? node.value : [node.value]).map(String).join('、')
  return `${field}${FILTER_OPS[node.op ?? ''] ?? node.op ?? ''}${value}`
}
