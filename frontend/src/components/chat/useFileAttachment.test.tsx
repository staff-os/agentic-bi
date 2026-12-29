import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, expect, it, vi } from 'vitest'
import { api } from '../../lib/api'
import type { FileInspection, QuestionFile } from '../../lib/questionFiles'
import { useFileAttachment } from './useFileAttachment'

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

const info: FileInspection = {
  measures: [{ key: 'field_1', name: '运费' }],
  times: [],
  rows: 3,
  dimensions: ['地区'],
  sheet: '明细',
  sheets: [{ name: '明细', rows: 4 }],
  excluded: 0,
  suggestedSums: ['field_1'],
}
const file: QuestionFile = {
  key: 'chatfile_' + 'e'.repeat(32),
  name: '运费.xlsx',
  rows: 3,
  dimensions: info.dimensions,
  metrics: ['运费', '记录数'],
  settings: {
    sheet: '明细',
    columns: 2,
    excluded: 0,
    times: [],
    measures: info.measures,
    timeField: '',
    selections: ['field_1:SUM'],
  },
  expiresAt: new Date(Date.now() + 80000).toISOString(),
}

async function setup() {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  const ready = vi.fn()
  const focus = vi.fn()
  const root = createRoot(document.createElement('div'))
  let state: ReturnType<typeof useFileAttachment>
  function Probe() {
    state = useFileAttachment(file, ready, focus)
    return null
  }
  await act(async () => root.render(<Probe />))
  return { ready, focus, read: () => state, unmount: () => act(() => root.unmount()) }
}

it('较早的文件检查晚到也不会覆盖更新的选择或再创建文件', async () => {
  const { read, ready, unmount } = await setup()
  let finish = () => {}
  vi.spyOn(api.questionFiles, 'inspect')
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = () => resolve(info)
        }),
    )
    .mockResolvedValueOnce(info)
  const create = vi.spyOn(api.questionFiles, 'create').mockResolvedValue(file)
  const selected = new File(['b'], '运费.xlsx')
  try {
    await act(async () => {
      const previous = read().upload(new File(['a'], '旧表.csv'))
      await read().upload(selected)
      finish()
      await previous
    })
    expect(ready).toHaveBeenCalledTimes(1)
    expect(create).toHaveBeenCalledTimes(1)
    expect(create).toHaveBeenCalledWith(selected, '明细', '', ['field_1:SUM'])
  } finally {
    unmount()
  }
})

it('多工作表先等待确认，取消时不创建附件，调整失败仍保留设置面板', async () => {
  const { read, ready, unmount } = await setup()
  vi.spyOn(api.questionFiles, 'inspect').mockResolvedValue({
    ...info,
    sheets: [...info.sheets, { name: '第二张', rows: 3 }],
    sheet: '',
    rows: 0,
  })
  const create = vi.spyOn(api.questionFiles, 'create')
  const adjust = vi.spyOn(api.questionFiles, 'adjust').mockRejectedValue(new Error('已失效'))
  try {
    await act(async () => read().upload(new File(['a'], '多张.xlsx')))
    expect(read().mode).toMatchObject({ kind: 'confirm' })
    act(() => read().close())
    expect(create).not.toHaveBeenCalled()
    act(() => read().adjust())
    await act(async () =>
      read().save({ kind: 'panel', file }, info, { timeField: '', methods: { field_1: 'AVG' } }),
    )
    expect(adjust).toHaveBeenCalledWith(file.key, '', ['field_1:AVG'])
    expect(ready).not.toHaveBeenCalled()
    expect(read().mode).toMatchObject({ kind: 'panel' })
    expect(read().error).toBe('已失效')
    expect(read().status).toBe('')
  } finally {
    unmount()
  }
})
