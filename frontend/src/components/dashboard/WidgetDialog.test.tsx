import { renderToStaticMarkup } from 'react-dom/server'
import { expect, it } from 'vitest'
import type { Widget, DataView } from '../../lib/dashboard'
import { PreviewBody } from './WidgetDialog'

const widget: Widget = {
  id: 'w',
  title: '按渠道',
  kind: 'line',
  linkage: true,
  followTime: true,
  layout: { w: 6, h: 'M' },
  query: {
    version: 'semq/v1',
    metrics: [{ metric: 'gmv' }],
    dimensions: [{ dimension: 'channel' }],
    time: { grain: 'day', range: { relative: 'last_week' } },
  },
}
function preview(masked: boolean, sameDay: boolean) {
  const data: DataView = {
    applied: [],
    ignored: [],
    timeFollowed: false,
    result: {
      status: 'ok',
      resultId: 'r',
      truncated: false,
      rowCount: 2,
      warnings: ['数据提示'],
      columns: [
        { name: 'period', role: 'time', label: '日期' },
        { name: 'channel', role: 'dimension', label: '渠道' },
        { name: 'gmv', role: 'metric', ref: 'metric:gmv', label: '金额' },
      ],
      rows: [
        { period: '01', channel: '***', gmv: 25 },
        { period: sameDay ? '01' : '02', channel: '***', gmv: 80 },
      ],
      lineage: {
        datasets: ['ds_trade'],
        calibers: ['gmv@v2'],
        unverified: false,
        maskedFields: masked ? ['渠道'] : [],
      },
    },
  }
  const host = document.createElement('div')
  host.innerHTML = renderToStaticMarkup(<PreviewBody widget={widget} data={data} />)
  return host
}
it.each([
  [false, true],
  [true, false],
])('冲突分组或脱敏系列只保留一份完整预览，脱敏 %s，同日 %s', (masked, sameDay) => {
  const view = preview(masked, sameDay)
  expect(view.querySelector('.chart')).toBeNull()
  expect(view.textContent).toContain('无法区分')
  expect(view.querySelectorAll('table')).toHaveLength(1)
  expect(view.querySelectorAll('tbody tr')).toHaveLength(2)
  expect(view.textContent?.match(/数据提示/g)).toHaveLength(1)
})
it('普通渠道跨日的趋势仍可绘图', () => {
  const view = preview(false, false)
  expect(view.querySelector('.chart')).not.toBeNull()
  expect(view.querySelectorAll('table')).toHaveLength(1)
})
