import { describe, it, expect, vi } from 'vitest'
import {
  isQuestionFile,
  fileShortcuts,
  questionFilesApi,
  canReuse,
  savedChoices,
  selectionsOf,
  inspectChoices,
  draftFields,
  metricLabel,
} from './questionFiles'
import { pin } from './workspace'

const file = {
  key: 'chatfile_' + 'a'.repeat(32),
  name: '示例.csv',
  rows: 4,
  metrics: ['金额', '记录数'],
  settings: {
    sheet: '明细',
    columns: 3,
    excluded: 0,
    times: [{ key: 'field_1', name: '日期' }],
    measures: [{ key: 'field_2', name: '金额' }],
    timeField: 'field_1',
    selections: ['field_2:SUM'],
  },
  dimensions: ['部门'],
  expiresAt: '2026-12-01T00:00:00Z',
}

describe('临时文件问数', () => {
  it('仅明确可加的单表和纯计数表直接挂载，空建议、多日期、多工作表需确认', () => {
    const base = { ...file, ...file.settings, sheets: [], suggestedSums: ['field_2'] }
    expect(inspectChoices(base)).toEqual({
      confirm: false,
      choices: { methods: { field_2: 'SUM' }, timeField: 'field_1' },
    })
    expect(inspectChoices({ ...base, measures: [], times: [] }).confirm).toBe(false)
    expect(inspectChoices({ ...base, suggestedSums: [] }).confirm).toBe(true)
    expect(
      inspectChoices({ ...base, times: [...base.times, { key: 'field_4', name: '签收日期' }] }),
    ).toMatchObject({ confirm: true, choices: { timeField: '' } })
    expect(
      inspectChoices({
        ...base,
        sheets: [
          { name: '明细', rows: 5 },
          { name: '汇总', rows: 3 },
        ],
      }).confirm,
    ).toBe(true)
  })
  it('只复用原版本实际保留的列，切工作表、选新日期或恢复已清空列需原文件', () => {
    const s = file.settings
    const choices = savedChoices(s)
    expect(selectionsOf(choices)).toEqual(s.selections)
    expect(canReuse(s, s.sheet, { ...choices, methods: { field_2: 'AVG', field_5: '' } })).toBe(
      true,
    )
    expect(canReuse(s, s.sheet, { ...choices, methods: { field_3: 'SUM' } })).toBe(false)
    expect(canReuse(s, s.sheet, { ...choices, timeField: 'field_3' })).toBe(false)
    expect(canReuse(s, '汇总', choices)).toBe(false)
  })
  it('不把有额外日期或筛选的草稿当成可覆盖的快捷问句', () => {
    expect(draftFields(file, '金额，按部门拆开')).toEqual({
      metric: '金额',
      group: '部门',
      custom: false,
    })
    expect(draftFields(file, '金额是多少？').metric).toBe('金额')
    expect(draftFields(file, '上周金额，按部门拆开').custom).toBe(true)
    expect(draftFields(file, '金额，按部门拆开，排前十').custom).toBe(true)
    expect(metricLabel(file, '金额')).toBe('金额 · 求和')
    expect(metricLabel(file, '记录数')).toBe('记录数')
  })
  it('严格匹配文件标识，文件和其他范围互斥', () => {
    const regular = { key: 'chatfile_orders', name: '订单' }
    expect(isQuestionFile(file.key)).toBe(true)
    expect(isQuestionFile(regular.key)).toBe(false)
    expect(pin([regular], file).list).toEqual([file])
    expect(pin([file], regular).list).toEqual([regular])
  })
  it('按实际指标和维度给出整表问法，不预设最近日期', () => {
    expect(fileShortcuts(file).map((s) => s.text)).toEqual([
      '记录数是多少？',
      '金额是多少？',
      '金额，按部门拆开',
    ])
    expect(fileShortcuts({ ...file, metrics: ['记录数'], dimensions: [] })).toEqual([
      { label: '记录数', text: '记录数是多少？' },
    ])
    expect(fileShortcuts(undefined)).toEqual([])
  })
  it('检查与创建使用同一工作表，提交保留所有显式选择', async () => {
    const send = vi.fn<(path: string, init?: RequestInit) => Promise<never>>()
    const files = questionFilesApi(send)
    const upload = new File(['data'], 'data.xlsx')
    await files.inspect(upload, '明细')
    await files.create(upload, '明细', 'field_3', ['field_4:SUM', 'field_5:MAX'])
    const calls = send.mock.calls
    expect(calls.map(([url]) => url)).toEqual([
      '/api/v1/question-files/inspect',
      '/api/v1/question-files',
    ])
    for (const [, init] of calls) {
      const body = init?.body as FormData
      expect(body.get('file')).toBe(upload)
      expect(body.get('sheet')).toBe('明细')
    }
    const body = calls[1]?.[1]?.body as FormData
    expect(body.get('timeField')).toBe('field_3')
    expect(body.getAll('measures')).toEqual(['field_4:SUM', 'field_5:MAX'])
    await files.get(file.key)
    await files.adjust(file.key, 'field_3', ['field_2:AVG'])
    expect(send).toHaveBeenCalledWith('/api/v1/question-files/' + file.key + '/adjust', {
      method: 'POST',
      body: JSON.stringify({ timeField: 'field_3', measures: ['field_2:AVG'] }),
    })
    await files.remove(file.key)
    expect(send).toHaveBeenCalledWith('/api/v1/question-files/' + file.key, { cache: 'no-store' })
    expect(send).toHaveBeenCalledWith('/api/v1/question-files/' + file.key, { method: 'DELETE' })
  })
})
