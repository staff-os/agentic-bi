import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, describe, expect, it } from 'vitest'
import { ImpactGraph } from './ImpactGraph'
import type { ImpactNetwork } from '../lib/impact'

const network: ImpactNetwork = {
  nodes: [
    { id: 'ds-1', kind: 'dataset', name: '交易渠道日汇总' },
    { id: 'm-1', kind: 'metric', name: '订单数' },
    { id: 'w-1', kind: 'widget', name: '渠道订单' },
  ],
  routes: [['ds-1', 'm-1', 'w-1']],
}

describe('ImpactGraph', () => {
  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('highlights the current resource as a passive anchor without filtering routes', () => {
    const host = document.createElement('div')
    document.body.appendChild(host)
    const root = createRoot(host)

    act(() => {
      root.render(<ImpactGraph current={network} anchorId="m-1" />)
    })

    const currentNode = host.querySelector<HTMLButtonElement>(
      'button[aria-label="关联指标 · 订单数"]',
    )
    expect(currentNode).not.toBeNull()
    expect(currentNode?.getAttribute('data-current')).toBe('true')
    expect(currentNode?.getAttribute('aria-pressed')).toBe('false')
    expect(currentNode?.textContent).toContain('当前指标')

    const upstreamNode = host.querySelector<HTMLButtonElement>(
      'button[aria-label="数据集 · 交易渠道日汇总"]',
    )
    expect(upstreamNode).not.toBeNull()
    expect(upstreamNode?.getAttribute('data-current')).toBeNull()
    expect(host.querySelector('button[aria-label="图表 · 渠道订单"]')).not.toBeNull()

    act(() => {
      root.unmount()
    })
  })
})
