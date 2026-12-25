import type { SettlementCard } from './types'

type Replay = NonNullable<SettlementCard['replay']>

/** 旧口径合计为 0 的问句算不出变化幅度。按合计判断，升级前保存的回放也适用。 */
function withoutBase(rows: Replay['rows']): string {
  const zero = rows.filter((r) => r.before === 0)
  if (zero.length === 0) return ''
  const changed = zero.filter((r) => r.after !== 0).length
  return (
    `${String(zero.length)} 条已验证问句的旧口径合计为 0，无法计算变化幅度` +
    (changed > 0 ? `（其中 ${String(changed)} 条的新口径合计不为 0）` : '')
  )
}

/** 口径回放的结论。算不出变化幅度时不显示 0.00%，以免被当成没有影响。 */
export function replaySummary(replay: Replay): string {
  const skipped = replay.incomplete?.length ?? 0
  if (replay.rows.length === 0) {
    return skipped > 0
      ? `回放：没有可比较的结果，${String(skipped)} 条已验证问句的结果都超过行数上限`
      : '回放：没有可比较的结果，该指标没有可用的已验证问句'
  }
  const notes = [
    withoutBase(replay.rows),
    skipped > 0 ? `${String(skipped)} 条已验证问句结果过多，没有比较` : '',
  ].filter(Boolean)
  if (replay.rows.every((r) => r.before === 0)) return `回放：${notes.join('；另有 ')}`
  const change = `回放：最大变化 ${(replay.maxAbsChange * 100).toFixed(2)}%`
  return notes.length > 0 ? `${change}，另有 ${notes.join('；')}` : change
}
