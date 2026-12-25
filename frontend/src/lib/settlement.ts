import type { SettlementCard } from './types'

/** 口径回放的结论。一条都没有比较时不给出变化幅度，以免被当成没有影响。 */
export function replaySummary(replay: NonNullable<SettlementCard['replay']>): string {
  const skipped = replay.incomplete?.length ?? 0
  if (replay.rows.length === 0) {
    return skipped > 0
      ? `回放：没有可比较的结果，${String(skipped)} 条已验证问句的结果都超过行数上限`
      : '回放：没有可比较的结果，该指标没有可用的已验证问句'
  }
  const change = `回放：最大变化 ${(replay.maxAbsChange * 100).toFixed(2)}%`
  return skipped > 0 ? `${change}，另有 ${String(skipped)} 条已验证问句结果过多，没有比较` : change
}
