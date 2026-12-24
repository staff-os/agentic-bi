import { describe, expect, it } from 'vitest'
import { choiceSummary, datasetChoice, usedDataset } from './datasetChoice'

describe('dataset choice', () => {
  it('reads which dataset an answer used and what it can be switched to', () => {
    expect(
      usedDataset({ dataset: { key: 'a', name: '门店', others: [{ key: 'b', name: '线上' }, 1] } }),
    ).toEqual({ key: 'a', name: '门店', others: [{ key: 'b', name: '线上' }] })
    expect(usedDataset({ dataset: { key: 'a', name: '门店' } })?.others).toEqual([])
    expect(usedDataset({})).toBeNull()
    expect(usedDataset({ dataset: 'a' })).toBeNull()
  })

  it('asks the same question of the other dataset', () => {
    expect(datasetChoice('上周退款', { key: 'b', name: '线上' })).toEqual({
      kind: 'dataset',
      text: '上周退款',
      value: 'b',
      label: '线上',
    })
  })

  it('says how often a pick was replaced, but not while it only observes', () => {
    const c = { checks: 12, picked: 8, asked: 3, switched: 1 }
    expect(choiceSummary({ mode: 'ACTIVE', ...c })).toContain('被换掉 1 次（12.5%）')
    expect(choiceSummary({ mode: 'SHADOW', ...c })).toBe(
      '判断 12 次：本来会直接选用 8 次，请用户选择 3 次',
    )
  })
})
