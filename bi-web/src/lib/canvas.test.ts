import { it, expect } from 'vitest'
import { arrange, autoLayout, adjust, pageOf } from './canvas'
import type { Widget } from './dashboard'
import { pivotMatrix, type Pivot } from './analysis'
const item = (id: string, page?: string): Widget => ({
  id,
  title: id,
  kind: 'text',
  text: '文本',
  layout: { w: 6, h: 'S', page },
  followTime: false,
  linkage: false,
})
it('画布在页签内避让、限制越界并恢复自动排版', () => {
  const list = [item('a'), item('b'), item('c', '其他')]
  const first = arrange(list, '首页')
  expect(first[1]?.layout.box).toEqual({ x: 6, y: 0, rows: 4 })
  const rect = { x: 0, y: 0, rows: 4, w: 6 }
  const moved = arrange(first, '首页', 'a', adjust(rect, 10, 0, false))
  expect(moved[0]?.layout.box?.x).toBe(6)
  expect(moved[1]?.layout.box?.y).toBe(4)
  expect(moved[2]?.layout.box).toBeUndefined()
  expect(adjust(rect, -10, 90, true)).toEqual({ ...rect, w: 3, rows: 24 })
  expect(pageOf(item('d'))).toBe('首页')
  expect(autoLayout(moved[0] ?? item('a')).layout.box).toBeUndefined()
})
it('分组小计使用重算的比率，行列转置保持总计', () => {
  const p: Pivot = {
    keys: [
      { name: 'area', label: '大区', role: 'dimension' },
      { name: 'city', label: '城市', role: 'dimension' },
    ],
    values: ['直播'],
    metrics: [{ name: 'rate', role: 'metric', label: '转化率' }],
    lines: [
      { key: ['华东', '南京'], cells: [[0.25]] },
      { key: ['华东', '苏州'], cells: [[0.5]] },
    ],
    cut: false,
  }
  const data = [
    { keys: ['area', 'channel'], rows: [{ area: '华东', channel: '直播', rate: 0.4 }] },
    { keys: ['area'], rows: [{ area: '华东', rate: 0.4 }] },
    { keys: [], rows: [{ rate: 0.4 }] },
  ]
  const result = pivotMatrix(p, 'channel', data, false)
  expect(result.lines[2]).toEqual({ label: '华东 小计', total: true, values: [0.4, 0.4] })
  expect(pivotMatrix(p, 'channel', data, true).lines.at(-1)?.values.at(-1)).toBe(0.4)
})
