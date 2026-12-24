import {
  leaves,
  rangeLabel,
  type DashboardSpec,
  type DataView,
  type FilterState,
  type JumpTarget,
  type TimeRange,
  type Widget,
} from './dashboard'
import { encodeParts } from './dashboardView'
import { DAY_LABEL } from './holidays'
import type { Catalog } from './types'

/**
 * Leading from a widget to another dashboard: the time and values behind the numbers on screen go
 * along as far as the target has filters for them, and whatever does not is named.
 */

/** What a viewer looks at in a widget, as filters. */
export interface Context {
  time: TimeRange | null
  values: Record<string, string[]>
  /** Conditions no filter can express, in words. */
  extra: string[]
}

export interface Arrival {
  dashboard: string
  /** The target's view parameter. */
  view: string
  notice: { ok: boolean; text: string }
}

/** The values both lists allow; the later choice when they share none. */
function narrow(before: string[] | undefined, next: string[]): string[] {
  const both = before?.filter((v) => next.includes(v)) ?? []
  return both.length > 0 ? both : next
}

/** The filters behind a widget's numbers, with the clicked value if there is one. */
export function contextOf(
  widget: Widget,
  spec: DashboardSpec,
  state: FilterState,
  data: DataView,
  picked: { dimension: string; value: string } | null,
): Context {
  const query = widget.query
  const values: Record<string, string[]> = {}
  const extra: string[] = []
  const own = leaves(query?.filters)
  const simple = own?.every((l) => l.op === 'in' || l.op === 'eq') ?? false
  if (own && simple) {
    for (const l of own) {
      const list = Array.isArray(l.value) ? l.value.map(String) : [String(l.value)]
      values[l.field] = narrow(values[l.field], list)
    }
  } else extra.push('组件自身的筛选条件')
  if (query?.having) extra.push('组件的指标条件')
  const only = DAY_LABEL[query?.time?.days ?? '']
  if (only) extra.push(`只统计${only}`)

  // 组件按某个维度展示时，这个维度上的联动不影响它自己。
  const shown = new Set(query?.dimensions.map((d) => d.dimension))
  for (const dim of data.applied) {
    const linked = shown.has(dim) ? undefined : state.linkage[dim]
    const v = linked?.length ? linked : state.dimensions[dim]
    if (v?.length) values[dim] = narrow(values[dim], v)
  }
  for (const step of data.drill?.path ?? []) values[step.dimension] = [step.value]
  if (picked) values[picked.dimension] = [picked.value]

  const followed = data.timeFollowed ? (state.time ?? spec.filters.time?.default) : undefined
  return { time: followed ?? query?.time?.range ?? null, values, extra }
}

/** Where a jump arrives: the target's filters set from the context, and what stayed behind. */
export function arrivalAt(
  id: string,
  target: JumpTarget,
  from: string,
  context: Context,
  catalog: Catalog | null,
): Arrival {
  const name = (k: string) => catalog?.dimensions.find((d) => d.key === k)?.name ?? k
  const has = new Set(target.dimensions)
  const entries = Object.entries(context.values)
  const taken = entries.filter(([k]) => has.has(k))
  const time = target.time ? context.time : null
  const carried = [
    ...(time ? [`时间「${rangeLabel(time)}」`] : []),
    ...taken.map(([k, v]) => `${name(k)}「${v.join('、')}」`),
  ]
  const lost = [
    ...(context.time && !target.time ? [`时间「${rangeLabel(context.time)}」`] : []),
    ...entries.filter(([k]) => !has.has(k)).map(([k, v]) => `${name(k)}「${v.join('、')}」`),
    ...context.extra,
  ]
  const text = [
    `从「${from}」跳转`,
    carried.length > 0 ? `已带入${carried.join('、')}` : '没有带入筛选',
    ...(lost.length > 0 ? [`这个看板没有对应的筛选器，未带入${lost.join('、')}`] : []),
  ]
  return {
    dashboard: id,
    view: encodeParts({ ...(time ? { t: time } : {}), d: Object.fromEntries(taken) }) ?? '',
    notice: { ok: lost.length === 0, text: `${text.join('，')}。` },
  }
}

/** What to tell an editor about a chosen target; null when everything goes along. */
export function targetNote(
  widget: { dimensions: string[]; hasTime: boolean },
  target: { time: boolean; dimensions: string[]; everyone: boolean },
  name: (k: string) => string,
): string | null {
  const missing = [
    ...(widget.hasTime && !target.time ? ['时间'] : []),
    ...widget.dimensions.filter((d) => !target.dimensions.includes(d)).map(name),
  ]
  const notes = [
    ...(missing.length > 0
      ? [`这个看板没有「${missing.join('」「')}」筛选器，跳转时不会带入，可以先在目标看板中添加`]
      : []),
    ...(target.everyone ? [] : ['这个看板仅创建人可见，其他人看不到跳转入口']),
  ]
  return notes.length > 0 ? `${notes.join('；')}。` : null
}
