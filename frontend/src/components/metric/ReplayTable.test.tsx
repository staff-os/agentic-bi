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

  it('被行数上限截断且没有可对比的取值时仍显示说明', () => {
    const root = display({ breakdown: [], coverage: { total: 60, truncated: true } })
    expect(root.textContent).toContain('对比不完整')
    expect(root.querySelector('table[aria-label="上周按渠道"]')).toBeNull()
  })
})
