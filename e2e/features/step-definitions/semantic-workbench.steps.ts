import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'
import { orgNav } from './session.steps.ts'

const region = (w: BiWorld, name: string): Locator =>
  w.page.getByRole('region', { name, exact: true })
const draft = (w: BiWorld): Locator => region(w, 'AI 建模草案面板')
const views = (w: BiWorld): Locator => region(w, '独立逻辑视图')
const bundle = (w: BiWorld): Locator => region(w, 'YAML 声明式语义包')
const editor = (w: BiWorld): Locator => bundle(w).getByLabel('YAML 语义定义')
const viewRow = (w: BiWorld, key: string): Locator =>
  views(w)
    .getByRole('row')
    .filter({ has: w.page.getByText(key, { exact: true }) })
const metricLink = (scope: Locator, metric: string): Locator =>
  scope.getByRole('button', { name: new RegExp(`\\(${metric}\\)$`) })

/** 概览卡片上的数量。 */
async function total(w: BiWorld, label: string): Promise<number> {
  const card = region(w, '语义资产概览')
    .locator('> div')
    .filter({ has: w.page.getByText(label, { exact: true }) })
  return Number(await card.locator('.bi-num').innerText())
}

/** 打开后按钮文字变为收起，已打开则保持不动。 */
async function openPanel(w: BiWorld, button: string, panel: Locator): Promise<void> {
  if (await panel.isVisible()) return
  await w.page.getByRole('button', { name: button, exact: true }).click()
  await expect(panel).toBeVisible()
}

/** 等逻辑视图列表取回后再核对，避免把加载中当成没有。 */
async function openViews(w: BiWorld): Promise<void> {
  await openPanel(w, '逻辑视图', views(w))
  await expect(views(w).getByText('加载逻辑视图…')).toHaveCount(0)
}

/** 第一次修改前记下概览里的逻辑视图数量。 */
async function rememberViews(w: BiWorld): Promise<void> {
  if (!w.notes.has('views')) w.notes.set('views', String(await total(w, '逻辑视图')))
}

Then('the workbench overview should match the assets I can access', async function (this: BiWorld) {
  const { api, token } = await signedIn(this.current?.user ?? '')
  const catalog = await send<{ key: string }[]>(api, token, 'get', '/api/v1/metrics')
  await api.dispose()
  const metrics = await total(this, '指标')
  expect(metrics).toBeGreaterThan(0)
  // 与指标目录一致，各业务域卡片的合计也一致，权限更低的用户看到的更少。
  expect(metrics).toBe(catalog.length)
  const cards = region(this, '业务域').locator('dl.props')
  await expect(cards).toHaveCount(await total(this, '业务域'))
  const listed = await cards.locator('div:has(> dt:text-is("指标")) dd').allInnerTexts()
  expect(listed.reduce((sum, n) => sum + Number(n), 0)).toBe(metrics)
  const wider = this.notes.get('metrics')
  if (wider) expect(metrics).toBeLessThan(Number(wider))
  this.notes.set('metrics', String(metrics))
})

When('I draft metrics from the prompt {string}', async function (this: BiWorld, prompt: string) {
  await openPanel(this, 'AI 建模草案', draft(this))
  await draft(this).getByLabel('描述业务分析场景与所需指标').fill(prompt)
  await draft(this).getByRole('button', { name: '生成建模草案' }).click()
  await expect(draft(this)).toContainText('不会自动发布')
})

Then(
  'the draft should point {string} to the existing metric {string}',
  async function (this: BiWorld, field: string, metric: string) {
    const row = draft(this)
      .getByRole('row')
      .filter({ hasText: `SUM(${field})` })
    await expect(row).toHaveCount(1)
    await expect(metricLink(row, metric)).toBeVisible()
    await expect(row).not.toContainText('未发现重复指标')
  },
)

Then(
  'I can open the existing metric {string} from the draft',
  async function (this: BiWorld, metric: string) {
    await metricLink(draft(this), metric).first().click()
    await expect(
      orgNav(this).getByRole('button', { name: '指标目录', exact: true }),
    ).toHaveAttribute('aria-current', 'page')
    await expect(this.page.getByRole('tab', { name: '即时分析' })).toBeVisible()
    await expect(this.page.locator('.page-head').first()).toContainText(metric)
  },
)

Then('I can neither draft, import nor edit from the workbench', async function (this: BiWorld) {
  await expect(this.page.getByRole('button', { name: '仅数据管理员可用' })).toBeDisabled()
  await openPanel(this, 'YAML 双向同步', bundle(this))
  await expect(bundle(this).getByRole('button', { name: '导出当前空间 YAML' })).toBeEnabled()
  await expect(bundle(this).getByRole('button', { name: '按治理流导入' })).toHaveCount(0)
  await openViews(this)
  await expect(views(this).getByRole('button', { name: '新建逻辑视图' })).toHaveCount(0)
})

When(
  'I create the logical view {string} named {string}',
  async function (this: BiWorld, key: string, name: string) {
    await rememberViews(this)
    await openViews(this)
    const panel = views(this)
    await panel.getByRole('button', { name: '新建逻辑视图' }).click()
    await panel.getByLabel('视图标识').fill(key)
    await panel.getByLabel('显示名称').fill(name)
    await panel.getByLabel('所属业务域').selectOption('trade')
    await panel
      .getByLabel('只读 SELECT / WITH SQL')
      .fill('SELECT dt, pay_amount FROM fct_trade_di WHERE is_test_account = 0')
    await panel.getByLabel(/^输出列定义/).fill('dt:DATE, pay_amount:DECIMAL')
    await panel.getByRole('button', { name: '创建逻辑视图' }).click()
  },
)

Then(
  'the logical view {string} should be listed with {int} columns',
  async function (this: BiWorld, key: string, columns: number) {
    await expect(viewRow(this, key)).toContainText(`${String(columns)} 列`)
    await expect(viewRow(this, key)).toContainText('v1')
    await expect(views(this).getByLabel('视图标识')).toHaveCount(0)
    await expect.poll(() => total(this, '逻辑视图')).toBe(Number(this.notes.get('views')) + 1)
  },
)

Then('the workbench should refuse it because the key is taken', async function (this: BiWorld) {
  await expect(views(this).getByRole('alert')).toContainText('已存在')
  await expect(views(this).getByLabel('显示名称')).toHaveValue('重复视图')
  await views(this).getByRole('button', { name: '取消新建' }).click()
  await expect(views(this)).not.toContainText('重复视图')
})

Then(
  'I can see the logical view {string} but not delete it',
  async function (this: BiWorld, key: string) {
    await openViews(this)
    await expect(viewRow(this, key)).toBeVisible()
    await expect(viewRow(this, key).getByRole('button')).toHaveCount(0)
  },
)

When(
  'I delete the logical view {string} after cancelling once',
  async function (this: BiWorld, key: string) {
    await openViews(this)
    const trigger = views(this).getByRole('button', { name: `删除逻辑视图 ${key}` })
    const dialog = this.page.locator('dialog[open]')
    await trigger.click()
    await expect(dialog).toContainText(key)
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(viewRow(this, key)).toBeVisible()
    await trigger.click()
    await dialog.getByRole('button', { name: '确认删除' }).click()
    await expect(dialog).toBeHidden()
  },
)

Then(
  'the logical view {string} should be gone from the list and the overview',
  async function (this: BiWorld, key: string) {
    await openViews(this)
    await expect(viewRow(this, key)).toHaveCount(0)
    await expect.poll(() => total(this, '逻辑视图')).toBe(Number(this.notes.get('views')))
  },
)

const viewEntry = (key: string, name: string): string =>
  `  - {key: ${key}, name: ${name}, domain: trade, dataSource: warehouse, sql: SELECT 1 AS id, ` +
  'columns: [{name: id, dataType: INT, description: 编号, visible: true}]}'

Then('the exported bundle should pass validation', async function (this: BiWorld) {
  await openPanel(this, 'YAML 双向同步', bundle(this))
  const check = bundle(this).getByRole('button', { name: '拓扑校验与 Diff 预览' })
  await expect(check).toBeDisabled()
  await bundle(this).getByRole('button', { name: '导出当前空间 YAML' }).click()
  await expect(editor(this)).toHaveValue(/semantic-bundle\/v1[\s\S]*ds_trade/)
  await check.click()
  await expect(bundle(this)).toContainText('校验通过（可导入）')
})

When(
  'I validate a bundle with the logical view {string} and a metric on a missing dataset',
  async function (this: BiWorld, key: string) {
    await rememberViews(this)
    await editor(this).fill(
      [
        'version: semantic-bundle/v1',
        'logicalViews:',
        viewEntry(key, '不应生效'),
        'metrics:',
        '  - {key: e2e_missing, name: 缺少来源, domain: trade, dataset: ds_absent}',
      ].join('\n'),
    )
    await bundle(this).getByRole('button', { name: '拓扑校验与 Diff 预览' }).click()
  },
)

Then(
  'the bundle should be rejected with the reason and {string} not created',
  async function (this: BiWorld, key: string) {
    await expect(bundle(this)).toContainText('校验未通过：发现 1 项问题')
    await expect(bundle(this)).toContainText('ds_absent 不存在')
    await bundle(this).getByRole('button', { name: '按治理流导入' }).click()
    await expect(bundle(this).getByRole('alert')).toContainText('YAML 校验未通过')
    await openViews(this)
    await expect(viewRow(this, key)).toHaveCount(0)
    expect(await total(this, '逻辑视图')).toBe(Number(this.notes.get('views')))
  },
)

When(
  'I import a bundle with the logical view {string} and a renamed metric',
  async function (this: BiWorld, key: string) {
    await openPanel(this, 'YAML 双向同步', bundle(this))
    await editor(this).fill(
      [
        'version: semantic-bundle/v1',
        'logicalViews:',
        viewEntry(key, '语义包视图'),
        'metrics:',
        '  - {key: gmv, name: 未经评审的名称, domain: trade, dataset: ds_trade}',
      ].join('\n'),
    )
    await bundle(this).getByRole('button', { name: '按治理流导入' }).click()
    const result = bundle(this).getByRole('status')
    await expect(result).toContainText('已按拓扑序同步 1 个逻辑视图')
    await expect(result).toContainText('待治理草稿清单')
  },
)

Then(
  'only the logical view {string} should take effect',
  async function (this: BiWorld, key: string) {
    const { api, token } = await signedIn('sam')
    const metrics = await send<{ key: string; name: string }[]>(
      api,
      token,
      'get',
      '/api/v1/metrics',
    )
    await api.dispose()
    expect(metrics.find((m) => m.key === 'gmv')?.name).toBe('GMV')
    await openViews(this)
    await expect(viewRow(this, key)).toContainText('语义包视图')
  },
)

When('the logical views fail to load once', async function (this: BiWorld) {
  await this.page.route(
    '**/api/v1/logical-views',
    (route) => route.fulfill({ status: 503, json: { message: '服务暂不可用' } }),
    { times: 1 },
  )
  await openPanel(this, '逻辑视图', views(this))
})

Then(
  'I should see the failure instead of an empty list and can reload it',
  async function (this: BiWorld) {
    await expect(views(this).getByRole('alert')).toContainText('逻辑视图加载失败')
    await expect(views(this)).not.toContainText('暂无独立逻辑视图')
    await views(this).getByRole('button', { name: '重新加载' }).click()
    await expect(views(this).getByRole('alert')).toHaveCount(0)
    await expect(
      views(this)
        .getByRole('table')
        .or(views(this).getByText(/^当前空间暂无独立逻辑视图/)),
    ).toBeVisible()
  },
)
