import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../../lib/api'
import type {
  AiDraftResponse,
  DomainCard,
  LogicalView,
  WorkbenchView,
  YamlValidationResult,
} from '../../lib/workbench'
import { LogicalViewsPanel } from './LogicalViewsPanel'
import { SemanticWorkbench } from './SemanticWorkbench'
import { YamlBundlePanel } from './YamlBundlePanel'

vi.mock('../../lib/api', () => ({
  api: {
    semanticWorkbench: vi.fn(),
    semanticAiDraft: vi.fn(),
    logicalViews: { list: vi.fn(), create: vi.fn(), remove: vi.fn() },
    semanticYaml: { exportYaml: vi.fn(), validate: vi.fn(), importYaml: vi.fn() },
  },
}))

const trade: DomainCard = {
  key: 'trade',
  name: '交易',
  datasetCount: 2,
  metricCount: 9,
  dimensionCount: 5,
  ontologyObjectCount: 1,
  ontologyRelationCount: 3,
  sampleMetrics: ['GMV', '订单数'],
}
const overview: WorkbenchView = {
  version: 12,
  summary: {
    domainCount: 1,
    datasetCount: 2,
    metricCount: 9,
    dimensionCount: 5,
    logicalViewCount: 4,
    ontologyObjectCount: 1,
    ontologyRelationCount: 3,
    pendingReviewCount: 6,
  },
  domains: [trade],
}
const orders: LogicalView = {
  key: 'active_orders',
  name: '有效订单',
  description: '',
  domain: 'trade',
  dataSource: 'warehouse',
  sql: 'SELECT 1',
  columns: [{ name: 'dt', dataType: 'DATE', description: '', visible: true }],
  owner: 'sam',
  revision: 3,
}

let host: HTMLElement
let root: Root

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  // jsdom 没有实现原生对话框的打开与关闭
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true
  }
  HTMLDialogElement.prototype.close = function () {
    this.open = false
  }
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  vi.resetAllMocks()
  vi.unstubAllGlobals()
})

const button = (name: string) => {
  const found = [...document.querySelectorAll('button')].find(
    (b) => (b.getAttribute('aria-label') ?? b.textContent).trim() === name,
  )
  if (!found) throw new Error('没有找到按钮 ' + name)
  return found
}
const press = (name: string) => act(async () => button(name).click())
const has = (name: string) =>
  [...document.querySelectorAll('button')].some((b) => b.textContent.trim() === name)
const type = (selector: string, value: string) =>
  act(async () => {
    const field = host.querySelector<HTMLInputElement | HTMLTextAreaElement>(selector)
    if (!field) throw new Error('没有找到输入框 ' + selector)
    const proto =
      field instanceof HTMLTextAreaElement
        ? HTMLTextAreaElement.prototype
        : HTMLInputElement.prototype
    Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(field, value)
    field.dispatchEvent(new Event('input', { bubbles: true }))
  })
const region = (name: string) => host.querySelector(`section[aria-label="${name}"]`)
const alertText = () => host.querySelector('[role="alert"]')?.textContent

describe('语义工作台', () => {
  const open = {
    onOpenDatasets: vi.fn(),
    onOpenMetrics: vi.fn(),
    onOpenSteward: vi.fn(),
    onOpenDataset: vi.fn(),
    onOpenMetric: vi.fn(),
  }
  const render = (isSteward: boolean) =>
    act(async () => root.render(<SemanticWorkbench isSteward={isSteward} {...open} />))

  it('按接口返回展示资产数量和业务域，并从入口打开对应页面', async () => {
    vi.mocked(api.semanticWorkbench).mockResolvedValue(overview)
    await render(true)
    const cards = [...(region('语义资产概览')?.children ?? [])].map((c) => c.textContent)
    expect(cards).toEqual([
      '业务域1',
      '数据集2',
      '逻辑视图4',
      '指标9',
      '维度5',
      '业务对象1',
      '待评审口径6',
    ])
    expect(region('业务域')?.textContent).toContain('语义快照版本 v12')
    expect(region('业务域')?.textContent).toContain('GMV')
    await press('进入数据集')
    await press('指标目录')
    await press('口径治理')
    expect(open.onOpenDatasets).toHaveBeenCalledOnce()
    expect(open.onOpenMetrics).toHaveBeenCalledOnce()
    expect(open.onOpenSteward).toHaveBeenCalledOnce()
  })

  it('概览加载失败时说明原因，不显示零值或空业务域', async () => {
    vi.mocked(api.semanticWorkbench).mockRejectedValue(new Error('服务暂不可用'))
    await render(true)
    expect(alertText()).toBe('服务暂不可用')
    expect(region('语义资产概览')).toBeNull()
    expect(host.textContent).not.toContain('暂无可见业务域')
  })

  it('没有治理权限时不能生成草案、导入语义包或新建视图', async () => {
    vi.mocked(api.semanticWorkbench).mockResolvedValue(overview)
    vi.mocked(api.logicalViews.list).mockResolvedValue([orders])
    await render(false)
    expect(button('仅数据管理员可用').disabled).toBe(true)
    await press('YAML 双向同步')
    expect(has('导出当前空间 YAML')).toBe(true)
    expect(has('按治理流导入')).toBe(false)
    await press('逻辑视图')
    expect(region('独立逻辑视图')?.textContent).toContain('有效订单')
    expect(has('新建逻辑视图')).toBe(false)
    expect(host.querySelector('[aria-label^="删除逻辑视图"]')).toBeNull()
  })

  it('草案逐项给出防重结论，可打开已有指标和匹配数据集', async () => {
    const draft: AiDraftResponse = {
      matchedDatasets: [
        {
          key: 'ds_trade',
          name: '交易明细',
          domain: 'trade',
          baseTable: 'fct_trade_di',
          fieldCount: 11,
          baseFilterCount: 2,
        },
      ],
      suggestedMetrics: [
        {
          datasetKey: 'ds_trade',
          datasetName: '交易明细',
          suggestedKey: 'ds_trade_pay_amount',
          suggestedName: '支付金额汇总',
          fieldKey: 'pay_amount',
          function: 'SUM',
          timeField: 'dt',
          duplicates: [
            {
              metricKey: 'gmv',
              metricName: 'GMV',
              domain: 'trade',
              matchType: 'SIMILAR_CALIBER',
              score: 0.9,
              reason: '',
              caliberSummary: '',
              suggestion: 'NEW_CALIBER_VERSION',
            },
          ],
        },
        {
          datasetKey: 'ds_trade',
          datasetName: '交易明细',
          suggestedKey: 'ds_trade_visits',
          suggestedName: '访问用户数汇总',
          fieldKey: 'visits',
          function: 'SUM',
          timeField: 'dt',
          duplicates: [],
        },
      ],
      suggestedBaseFilters: [],
      notices: ['以上为只读建模草案，不会自动发布'],
    }
    vi.mocked(api.semanticWorkbench).mockResolvedValue(overview)
    vi.mocked(api.semanticAiDraft).mockResolvedValue(draft)
    await render(true)
    await press('AI 建模草案')
    await press('交易经营分析')
    await press('生成建模草案')
    expect(vi.mocked(api.semanticAiDraft).mock.calls[0]?.[0].prompt).toContain('核心成交指标')
    const rows = [...host.querySelectorAll('tbody tr')].map((r) => r.textContent)
    expect(rows[0]).toContain('同字段相近口径')
    expect(rows[0]).toContain('建议新增口径版本')
    expect(rows[0]).not.toContain('可新建')
    expect(rows[1]).toContain('未发现重复指标，可新建')
    await press('GMV (gmv)')
    expect(open.onOpenMetric).toHaveBeenCalledWith('gmv')
    const dataset = [...host.querySelectorAll('button')].find((b) =>
      b.textContent.includes('(ds_trade)'),
    )
    expect(dataset?.textContent).toContain('已设 2 条默认过滤')
    await act(async () => dataset?.click())
    expect(open.onOpenDataset).toHaveBeenCalledWith('ds_trade')
  })

  it('草案生成失败时显示原因，并可重试', async () => {
    vi.mocked(api.semanticWorkbench).mockResolvedValue(overview)
    vi.mocked(api.semanticAiDraft).mockRejectedValue(new Error('没有权限'))
    await render(true)
    await press('AI 建模草案')
    await press('生成建模草案')
    expect(alertText()).toBe('没有权限')
    expect(button('生成建模草案').disabled).toBe(false)
  })
})

describe('逻辑视图', () => {
  const changed = vi.fn()
  const render = () =>
    act(async () =>
      root.render(<LogicalViewsPanel isSteward domains={[trade]} onChanged={changed} />),
    )

  it('加载失败只说明原因，不能当成没有视图，重新加载后恢复', async () => {
    vi.mocked(api.logicalViews.list)
      .mockRejectedValueOnce(new Error('网络中断'))
      .mockResolvedValue([orders])
    await render()
    expect(alertText()).toContain('网络中断')
    expect(host.textContent).not.toContain('暂无独立逻辑视图')
    expect(host.querySelector('h3')?.textContent).not.toContain('0')
    await press('重新加载')
    expect(host.querySelector('[role="alert"]')).toBeNull()
    expect(host.textContent).toContain('有效订单')
  })

  it('没有视图时说明用途', async () => {
    vi.mocked(api.logicalViews.list).mockResolvedValue([])
    await render()
    expect(host.textContent).toContain('暂无独立逻辑视图')
  })

  it('新建时拆分列定义并去掉首尾空格，成功后刷新列表和概览', async () => {
    vi.mocked(api.logicalViews.list).mockResolvedValueOnce([]).mockResolvedValue([orders])
    vi.mocked(api.logicalViews.create).mockResolvedValue(orders)
    await render()
    await press('新建逻辑视图')
    await type('#lv-key', ' active_orders ')
    await type('#lv-name', '有效订单')
    await type('#lv-sql', ' SELECT dt FROM fct_trade_di ')
    await type('#lv-cols', 'dt:DATE, note')
    await press('创建逻辑视图')
    expect(api.logicalViews.create).toHaveBeenCalledWith({
      key: 'active_orders',
      name: '有效订单',
      domain: 'trade',
      dataSource: 'warehouse',
      sql: 'SELECT dt FROM fct_trade_di',
      columns: [
        { name: 'dt', dataType: 'DATE', description: '', visible: true },
        { name: 'note', dataType: 'STRING', description: '', visible: true },
      ],
    })
    expect(host.textContent).toContain('1 列')
    expect(host.textContent).toContain('v3')
    expect(host.querySelector('#lv-key')).toBeNull()
    expect(changed).toHaveBeenCalledOnce()
  })

  it('新建失败保留已填内容', async () => {
    vi.mocked(api.logicalViews.list).mockResolvedValue([])
    vi.mocked(api.logicalViews.create).mockRejectedValue(new Error('逻辑视图标识已存在'))
    await render()
    await press('新建逻辑视图')
    await type('#lv-key', 'active_orders')
    await press('创建逻辑视图')
    expect(alertText()).toContain('逻辑视图标识已存在')
    expect(host.querySelector<HTMLInputElement>('#lv-key')?.value).toBe('active_orders')
    expect(changed).not.toHaveBeenCalled()
  })

  it('删除需二次确认，被引用时保留视图并在弹窗说明原因', async () => {
    vi.mocked(api.logicalViews.list).mockResolvedValue([orders])
    vi.mocked(api.logicalViews.remove).mockRejectedValue(new Error('仍被数据集引用'))
    await render()
    await press('删除逻辑视图 active_orders')
    expect(api.logicalViews.remove).not.toHaveBeenCalled()
    await press('确认删除')
    expect(api.logicalViews.remove).toHaveBeenCalledWith('active_orders')
    expect(document.querySelector('dialog')?.textContent).toContain('仍被数据集引用')
    expect(host.querySelector('tbody')?.textContent).toContain('有效订单')
    expect(changed).not.toHaveBeenCalled()
  })
})

describe('YAML 语义包', () => {
  const imported = vi.fn()
  const invalid: YamlValidationResult = {
    valid: false,
    topologicalOrder: ['logicalViews', 'datasets'],
    issues: [{ kind: 'metric', key: 'gmv', level: 'ERROR', message: '数据集不存在' }],
    diffs: [{ kind: 'metric', key: 'gmv', action: 'UPDATE', summary: '' }],
    duplicates: [],
  }
  const render = () =>
    act(async () => root.render(<YamlBundlePanel isSteward onImported={imported} />))

  it('内容为空时不能校验或导入，导出后填入编辑区', async () => {
    vi.mocked(api.semanticYaml.exportYaml).mockResolvedValue({
      version: 1,
      schemaVersion: 'semantic-bundle/v1',
      yaml: 'version: semantic-bundle/v1',
    })
    await render()
    expect(button('拓扑校验与 Diff 预览').disabled).toBe(true)
    expect(button('按治理流导入').disabled).toBe(true)
    await press('导出当前空间 YAML')
    expect(host.querySelector('textarea')?.value).toBe('version: semantic-bundle/v1')
    expect(button('拓扑校验与 Diff 预览').disabled).toBe(false)
  })

  it('列出校验问题，修改内容后清除旧结论', async () => {
    vi.mocked(api.semanticYaml.validate).mockResolvedValue(invalid)
    await render()
    await type('#wb-yaml-editor', 'metrics: []')
    await press('拓扑校验与 Diff 预览')
    expect(host.textContent).toContain('校验未通过：发现 1 项问题')
    expect(host.textContent).toContain('[metric:gmv] 数据集不存在')
    expect(host.textContent).toContain('UPDATE · metric:gmv')
    await type('#wb-yaml-editor', 'metrics: [1]')
    expect(host.textContent).not.toContain('校验未通过')
  })

  it('导入成功展示待治理提示并刷新概览，失败时不刷新', async () => {
    vi.mocked(api.semanticYaml.importYaml)
      .mockRejectedValueOnce(new Error('YAML 校验未通过'))
      .mockResolvedValue({
        valid: true,
        logicalViewsApplied: 1,
        pendingGovernanceDiffs: [],
        duplicates: [],
        notices: ['已按拓扑序同步 1 个逻辑视图'],
      })
    await render()
    await type('#wb-yaml-editor', 'logicalViews: []')
    await press('按治理流导入')
    expect(alertText()).toContain('YAML 校验未通过')
    expect(imported).not.toHaveBeenCalled()
    await press('按治理流导入')
    expect(host.querySelector('[role="alert"]')).toBeNull()
    expect(host.querySelector('[role="status"]')?.textContent).toContain('已按拓扑序同步 1')
    expect(imported).toHaveBeenCalledOnce()
  })
})
