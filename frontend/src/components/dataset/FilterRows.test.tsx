import { act, useState } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { emptyMetric, type DatasetSpec, type FilterSpec } from '../../lib/dataset'
import type { EditorContext } from './DatasetEditor'
import { MetricsTab } from './MetricsTab'
import { ModelTab } from './ModelTab'

vi.mock('../../lib/api', () => ({ api: { datasets: {} } }))
vi.mock('./ModelingAdvice', () => ({ ModelingAdvice: () => null }))
vi.mock('./SegmentsPanel', () => ({ SegmentsPanel: () => null }))

const condition: FilterSpec = { field: 'channel', op: 'in', values: ['APP', '门店'] }

function spec(): DatasetSpec {
  const field = {
    alias: 'f',
    description: '',
    sensitivity: 0,
    hidden: false,
    dimension: null,
    suspectedSensitive: false,
  }
  return {
    key: 'traffic',
    name: '流量',
    description: '',
    domain: 'trade',
    dataSource: 'warehouse',
    grain: '',
    freshnessSla: '',
    base: { table: 'fct_traffic_di', alias: 'f' },
    joins: [],
    timeField: null,
    fields: [
      {
        ...field,
        key: 'channel',
        column: 'channel',
        dataType: 'VARCHAR',
        role: 'DIMENSION',
        name: '渠道',
      },
      {
        ...field,
        key: 'views',
        column: 'views',
        dataType: 'BIGINT',
        role: 'MEASURE',
        name: '浏览量',
      },
    ],
    dimensions: [],
    metrics: [
      {
        ...emptyMetric(),
        key: 'pv',
        name: '浏览量',
        aggregation: { function: 'SUM', field: 'views' },
        filters: [condition],
      },
    ],
    baseFilters: [condition],
  }
}

let host: HTMLElement
let root: Root
let draft: DatasetSpec

function Editor({
  tab: Tab,
  onDraft,
}: {
  tab: typeof ModelTab
  onDraft: (next: DatasetSpec) => void
}) {
  const [value, setValue] = useState(spec)
  const ctx = {
    datasetKey: 'traffic',
    draft: value,
    setDraft: (next: DatasetSpec) => {
      setValue(next)
      onDraft(next)
    },
    readOnly: false,
    options: { metrics: [], dimensions: [] },
    view: { publishedMetrics: [] },
    issues: [],
  } as unknown as EditorContext
  return <Tab ctx={ctx} />
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
})

const open = (tab: typeof ModelTab) =>
  act(async () => root.render(<Editor tab={tab} onDraft={(next) => (draft = next)} />))
const input = (label: string) =>
  host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)
const press = (name: string) =>
  act(async () =>
    [...host.querySelectorAll('button')].find((b) => b.textContent.trim() === name)?.click(),
  )
const choose = (label: string, value: string) =>
  act(async () => {
    const select = host.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`)
    if (!select) throw new Error('没有找到下拉框 ' + label)
    select.value = value
    select.dispatchEvent(new Event('change', { bubbles: true }))
  })

it('默认过滤改为「为空」时清掉取值，换其他运算符时保留', async () => {
  await open(ModelTab)
  await choose('默认过滤运算符 1', 'not_in')
  expect(draft.baseFilters).toEqual([{ ...condition, op: 'not_in' }])
  await choose('默认过滤运算符 1', 'is_null')
  expect(draft.baseFilters).toEqual([{ field: 'channel', op: 'is_null', values: [] }])
  expect(input('默认过滤取值 1')).toBeNull()
  await choose('默认过滤运算符 1', 'in')
  expect(input('默认过滤取值 1')?.value).toBe('')
})

it('默认过滤的取值可以用中文逗号分隔', async () => {
  await open(ModelTab)
  await act(async () => {
    const box = input('默认过滤取值 1')
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
      box,
      'APP，小程序, 门店',
    )
    box?.dispatchEvent(new Event('input', { bubbles: true }))
  })
  expect(draft.baseFilters?.[0]?.values).toEqual(['APP', '小程序', '门店'])
})

it('指标条件改为「为空」时清掉取值，输入框不再显示旧内容', async () => {
  await open(MetricsTab)
  await press('编辑')
  expect(input('条件 1 取值')?.value).toBe('APP，门店')
  await choose('条件 1 运算符', 'is_null')
  expect(input('条件 1 取值')?.value).toBe('')
  expect(input('条件 1 取值')?.disabled).toBe(true)
  await act(async () =>
    host
      .querySelector('form')
      ?.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })),
  )
  expect(draft.metrics[0]?.filters).toEqual([{ field: 'channel', op: 'is_null', values: [] }])
})
