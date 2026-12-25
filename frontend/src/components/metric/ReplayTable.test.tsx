import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import type { Replay } from '../../lib/metrics'
import { ReplayTable } from './ReplayTable'

const row = { label: '线下', before: 200, after: 100, change: -0.5 }

function display(part: Partial<Replay>) {
  const root = document.createElement('div')
  const replay: Replay = {
    weeks: [{ ...row, label: '2026-12-07' }],
    dimension: 'channel',
    breakdown: [row],
    coverage: { total: 1, truncated: false },
    by: 'sam',
    at: '',
    ...part,
  }
  root.innerHTML = renderToStaticMarkup(
    <ReplayTable
      replay={replay}
      format="number"
      unit=""
      beforeLabel="当前 v1"
      afterLabel="v2"
      dimensionName="渠道"
    />,
  )
  return root
}

describe('试算对比', () => {
  it('取值已列全时不加说明', () => {
    const root = display({})
    expect(root.querySelector('h4')?.textContent).toBe('上周按渠道')
    expect(root.querySelectorAll('table[aria-label="上周按渠道"] tbody tr')).toHaveLength(1)
    expect(root.textContent).not.toContain('省略')
  })

  it('注明省略了多少取值', () => {
    expect(display({ coverage: { total: 64, truncated: false } }).textContent).toContain(
      '共 64 个取值，按新旧差值从大到小列出 1 个，省略 63 个。',
    )
  })

  it('脱敏后名称相同的取值分别列出并说明', () => {
    const masked = { ...row, label: '******' }
    const root = display({
      breakdown: [masked, { ...masked, before: 50, after: 50, change: 0 }],
      coverage: { total: 2, truncated: false },
    })
    expect(root.querySelectorAll('table[aria-label="上周按渠道"] tbody tr')).toHaveLength(2)
    expect(root.textContent).toContain('每一行仍是一个单独的取值')
  })

  it('被行数上限截断时说明对比不完整', () => {
    const root = display({ coverage: { total: 10000, truncated: true } })
    expect(root.textContent).toContain('只读到 10000 个，对比不完整')
  })
})
