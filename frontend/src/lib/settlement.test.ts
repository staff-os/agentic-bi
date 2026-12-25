import { describe, expect, it } from 'vitest'
import { replaySummary } from './settlement'

const replay = {
  caliber: 'gmv_v4',
  maxAbsChange: 0,
  rows: [] as { before: number; after: number }[],
  incomplete: [],
}
const same = { before: 10, after: 10 }

describe('replaySummary', () => {
  it('shows the largest change of the compared questions', () => {
    expect(replaySummary({ ...replay, rows: [same], maxAbsChange: 0.1234 })).toBe(
      '回放：最大变化 12.34%',
    )
    expect(
      replaySummary({ ...replay, rows: [same], maxAbsChange: 0.1234, incomplete: ['a', 'b'] }),
    ).toBe('回放：最大变化 12.34%，另有 2 条已验证问句结果过多，没有比较')
  })

  it('keeps a real zero apart from nothing compared', () => {
    expect(replaySummary({ ...replay, rows: [same] })).toBe('回放：最大变化 0.00%')
    expect(replaySummary({ ...replay, incomplete: ['a'] })).toBe(
      '回放：没有可比较的结果，1 条已验证问句的结果都超过行数上限',
    )
    expect(replaySummary(replay)).toBe('回放：没有可比较的结果，该指标没有可用的已验证问句')
  })

  it('says when the current total is zero instead of showing no change', () => {
    const grown = { before: 0, after: 1_000_000 }
    const empty = { before: 0, after: 0 }
    expect(replaySummary({ ...replay, rows: [grown] })).toBe(
      '回放：1 条已验证问句的旧口径合计为 0，无法计算变化幅度（其中 1 条的新口径合计不为 0）',
    )
    expect(replaySummary({ ...replay, rows: [empty], incomplete: ['a'] })).toBe(
      '回放：1 条已验证问句的旧口径合计为 0，无法计算变化幅度；另有 1 条已验证问句结果过多，没有比较',
    )
    expect(
      replaySummary({
        ...replay,
        rows: [same, grown, empty],
        maxAbsChange: 0.05,
        incomplete: ['a'],
      }),
    ).toBe(
      '回放：最大变化 5.00%，另有 2 条已验证问句的旧口径合计为 0，无法计算变化幅度（其中 1 条的新口径合计不为 0）；1 条已验证问句结果过多，没有比较',
    )
  })

  it('reads replays saved before skipped questions were recorded', () => {
    expect(replaySummary({ caliber: 'gmv_v4', maxAbsChange: 0.05, rows: [same] })).toBe(
      '回放：最大变化 5.00%',
    )
    expect(replaySummary({ caliber: 'gmv_v4', maxAbsChange: 0, rows: [] })).toContain(
      '没有可比较的结果',
    )
  })
})
