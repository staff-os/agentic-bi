import { Given, Then, When, type DataTable } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, useTheme } from './session.steps.ts'

export async function sourceAction(w: BiWorld, name: string) {
  await w.page.getByRole('button', { name: '数据源更多操作' }).click()
  await w.page.getByRole('menuitem', { name, exact: true }).click()
}

const form = (w: BiWorld) => w.page.getByRole('form', { name: '连接信息' })

When(
  'I start creating a data source of type {string}',
  async function (this: BiWorld, type: string) {
    await this.page.getByRole('button', { name: '新建数据源' }).click()
    await this.page.getByRole('button', { name: new RegExp(`^${type}`) }).click()
    await expect(form(this)).toBeVisible()
  },
)

When('I fill in the connection form:', async function (this: BiWorld, table: DataTable) {
  for (const [label, value] of table.raw()) {
    await form(this)
      .getByLabel(label, { exact: true })
      .fill(value ?? '')
  }
})

Then('the connection form should start with:', async function (this: BiWorld, table: DataTable) {
  await form(this).getByText('高级选项').click()
  for (const [label, value] of table.raw()) {
    await expect(form(this).getByLabel(label ?? '', { exact: true })).toHaveValue(value ?? '')
  }
})

When('I test the connection', async function (this: BiWorld) {
  await form(this).getByRole('button', { name: '测试连接' }).click()
})

Then('the connection test should succeed', async function (this: BiWorld) {
  await expect(form(this).getByRole('status')).toContainText('连接成功')
})

Then(
  'the connection test should fail with {string}',
  async function (this: BiWorld, title: string) {
    await expect(form(this).getByRole('alert')).toContainText(title, { timeout: 20_000 })
  },
)

Then('the hint should mention {string}', async function (this: BiWorld, text: string) {
  await expect(form(this).getByRole('alert')).toContainText(text)
})

Then('saving should wait for a successful connection test', async function (this: BiWorld) {
  await expect(form(this).getByRole('button', { name: '保存' })).toBeDisabled()
})

When('I save the data source', async function (this: BiWorld) {
  await form(this).getByRole('button', { name: '保存' }).click()
})

Then(
  'I should see the data source {string} with status {string}',
  async function (this: BiWorld, name: string, status: string) {
    const heading = this.page.getByRole('heading', { level: 2, name: new RegExp(name) })
    await expect(heading).toBeVisible()
    await expect(heading).toContainText(status)
  },
)

Then('the synced tables should include {string}', async function (this: BiWorld, table: string) {
  await expect(
    this.page.getByRole('list', { name: '表' }).getByRole('button', { name: new RegExp(table) }),
  ).toBeVisible()
})

When('I open the table {string}', async function (this: BiWorld, table: string) {
  await this.page
    .getByRole('list', { name: '表' })
    .getByRole('button', { name: new RegExp(table) })
    .click()
  await expect(this.page.getByRole('table', { name: '字段' })).toBeVisible()
})

Then('I should see the column {string}', async function (this: BiWorld, column: string) {
  await expect(
    this.page.getByRole('table', { name: '字段' }).getByRole('cell', { name: column, exact: true }),
  ).toBeVisible()
})

When('I preview the data', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '预览数据' }).click()
  await expect(this.page.getByRole('table', { name: '数据预览' })).toBeVisible()
})

Then('I should see sample rows', async function (this: BiWorld) {
  const rows = this.page.getByRole('table', { name: '数据预览' }).getByRole('row')
  await expect(rows.nth(1)).toBeVisible()
  expect(await rows.count()).toBeGreaterThan(1)
})

Then('the column {string} should be masked', async function (this: BiWorld, column: string) {
  const preview = this.page.getByRole('table', { name: '数据预览' })
  const headers = await preview.getByRole('columnheader').allTextContents()
  const index = headers.findIndex((h) => h.toLowerCase() === column)
  expect(index).toBeGreaterThanOrEqual(0)
  const values = await preview.getByRole('row').nth(1).getByRole('cell').nth(index).textContent()
  expect(values).toBe('******')
  await expect(this.page.getByText(`已脱敏：${column}`)).toBeVisible()
})

Given(
  'a data source {string} with key {string} connected to {string}',
  async function (this: BiWorld, name: string, key: string, database: string) {
    await openTab(this, '数据源')
    await this.page.getByRole('button', { name: '新建数据源' }).click()
    await this.page.getByRole('button', { name: /^H2 内存库/ }).click()
    await form(this).getByLabel('显示名称', { exact: true }).fill(name)
    await form(this).getByLabel('标识', { exact: true }).fill(key)
    await form(this).getByLabel('内存库名称', { exact: true }).fill(database)
    await form(this).getByLabel('用户名', { exact: true }).fill('sa')
    await form(this).getByRole('button', { name: '测试连接' }).click()
    await expect(form(this).getByRole('status')).toContainText('连接成功')
    await form(this).getByRole('button', { name: '保存' }).click()
    await expect(this.page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
  },
)

When(
  'I edit the data source and rename it to {string}',
  async function (this: BiWorld, name: string) {
    await sourceAction(this, '编辑')
    const password = form(this).getByLabel('密码', { exact: true })
    await expect(password).toHaveAttribute('placeholder', '已保存，留空则不修改')
    await expect(password).toHaveValue('')
    await form(this).getByLabel('显示名称', { exact: true }).fill(name)
    await expect(form(this).getByRole('button', { name: '保存' })).toBeEnabled()
    await form(this).getByRole('button', { name: '保存' }).click()
  },
)

When(
  'I change the account of the data source to {string}',
  async function (this: BiWorld, user: string) {
    await sourceAction(this, '编辑')
    await form(this).getByLabel('用户名', { exact: true }).fill(user)
  },
)

Then('the form should ask for the password again', async function (this: BiWorld) {
  await expect(form(this).getByLabel('密码', { exact: true })).toHaveAttribute(
    'placeholder',
    '主机、端口或用户名已修改，请重新输入',
  )
})

Then('the activity log should show {string}', async function (this: BiWorld, action: string) {
  await this.page.getByRole('tab', { name: '操作记录' }).click()
  await expect(
    this.page
      .getByRole('table', { name: '操作记录' })
      .getByRole('cell', { name: action, exact: true })
      // The log outlives the source, so a repeated run on one server finds earlier entries too.
      .first(),
  ).toBeVisible()
})

Then(
  'I can cancel deleting the data source {string}',
  async function (this: BiWorld, name: string) {
    const trigger = this.page.getByRole('button', { name: '数据源更多操作' })
    const dialog = this.page.getByRole('dialog', { name: '删除数据源' })
    await sourceAction(this, '删除')
    await expect(dialog).toHaveJSProperty('open', true)
    await expect(dialog).toHaveAccessibleDescription(`${name} 已同步的表结构将一并删除，不可撤销。`)
    await expect(dialog.getByRole('button', { name: '确认删除' })).not.toBeFocused()
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(trigger).toBeFocused()
    await sourceAction(this, '删除')
    await this.page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(trigger).toBeFocused()
  },
)

When('I create a draft using this source', async function (this: BiWorld) {
  const draft = this.page.getByRole('form', { name: '新建数据集' })
  await draft.getByLabel('名称', { exact: true }).fill('引用测试草稿')
  await draft.getByLabel('标识', { exact: true }).fill('e2e_source_usage')
  await draft.getByRole('button', { name: '创建并开始建模' }).click()
  await expect(this.page.getByRole('heading', { level: 2 })).toContainText('引用测试草稿')
})

Then('the delete dialog should lead to the referencing draft', async function (this: BiWorld) {
  await sourceAction(this, '删除')
  const dialog = this.page.getByRole('dialog', { name: '删除数据源' })
  await expect(dialog).toContainText('1 个数据集')
  await expect(dialog.getByRole('button', { name: '确认删除' })).toHaveCount(0)
  await dialog.getByRole('button', { name: '查看引用' }).click()
  await expect(this.page.getByRole('list', { name: '引用的数据集' })).toContainText('引用测试草稿')
})

When('I delete the data source', async function (this: BiWorld) {
  await sourceAction(this, '删除')
  const dialog = this.page.getByRole('dialog', { name: '删除数据源' })
  await expect(dialog).toContainText('不可撤销')
  await dialog.getByRole('button', { name: '确认删除' }).click()
})

export async function expectSourceDeleted(page: Page, name: string) {
  // A missing row on the first page does not prove that the source was deleted.
  await page.getByLabel('搜索数据源', { exact: true }).fill(name)
  await expect(page.getByText(/没有符合条件的数据源/)).toBeVisible()
  await expect(
    page
      .getByRole('table', { name: '数据源', exact: true })
      .getByRole('button', { name, exact: true }),
  ).toHaveCount(0)
  await page.getByLabel('搜索数据源', { exact: true }).clear()
  await expect(page.getByRole('table', { name: '数据源', exact: true })).toBeVisible()
}

Then('the data source list should not show {string}', async function (this: BiWorld, name: string) {
  await expectSourceDeleted(this.page, name)
})

export async function openSourceDetails(page: Page, name: string) {
  await page.getByLabel('搜索数据源', { exact: true }).fill(name)
  const split = await page
    .getByRole('button', { name: '分栏查阅', exact: true })
    .getAttribute('aria-pressed')
  await page
    .getByRole('table', { name: '数据源', exact: true })
    .getByRole('button', { name, exact: true })
    .click()
  if (split === 'true') {
    const panel = page.getByRole('region', { name: '数据源预览' })
    await expect(panel).toContainText(name)
    await panel.getByRole('button', { name: '完整详情', exact: true }).click()
  }
  await expect(page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
  await expect(page.getByRole('tab', { name: '表与字段' })).toHaveAttribute('aria-selected', 'true')
}

When('I open the data source {string}', async function (this: BiWorld, name: string) {
  await openSourceDetails(this.page, name)
})

Then('I should be told the source is managed by the deployment', async function (this: BiWorld) {
  await expect(this.page.getByText('内置数据源由部署配置管理')).toBeVisible()
})

Then('I should not be offered to delete it', async function (this: BiWorld) {
  const menu = this.page.getByRole('button', { name: '数据源更多操作' })
  await menu.click()
  await expect(this.page.getByRole('menuitem', { name: /查看血缘/ })).toBeVisible()
  await expect(this.page.getByRole('menuitem', { name: /删除|编辑/ })).toHaveCount(0)
  await this.page.keyboard.press('Escape')
  await expect(this.page.getByRole('button', { name: '删除', exact: true })).toHaveCount(0)
  await expect(this.page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
})

When('I open the detail tab {string}', async function (this: BiWorld, tab: string) {
  await this.page.getByRole('tab', { name: new RegExp(`^${tab}`) }).click()
})

Then('I should see the datasets that use it', async function (this: BiWorld) {
  const list = this.page.getByRole('list', { name: '引用的数据集' })
  await expect(list).toBeVisible()
  expect(await list.getByRole('listitem').count()).toBeGreaterThan(0)
})

Then('I should be refused access to data sources', async function (this: BiWorld) {
  await expect(this.page.getByRole('alert')).toContainText('数据管理员')
  await expect(this.page.getByRole('button', { name: '新建数据源' })).toHaveCount(0)
})

When('I sync its structure by hand', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '同步元数据' }).click()
})

Then('the sync should finish in the background', async function (this: BiWorld) {
  await expect(this.page.getByText(/^同步完成：新增 0 张、删除 0 张、变更 0 张/)).toBeVisible()
  await expect(this.page.getByRole('button', { name: '同步元数据' })).toBeEnabled()
})

When(
  'I import the sheet {string} of a workbook as {string} with key {string}',
  async function (this: BiWorld, sheet: string, name: string, key: string) {
    await openTab(this, '数据源')
    await this.page.getByRole('button', { name: '新建数据源' }).click()
    await this.page.getByRole('button', { name: /Excel \/ CSV 上传/ }).click()
    const file = this.page.getByRole('form', { name: '导入文件' })
    await file.getByLabel('显示名称').fill(name)
    await file.getByLabel('标识', { exact: true }).fill(key)
    await file.getByLabel('选择文件').setInputFiles('features/fixtures/device-traffic.xlsx')
    await file.getByLabel('工作表').selectOption(sheet)
    await file.getByRole('button', { name: '导入并预览' }).click()
    await expect(this.page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
  },
)

const previewData = async (world: BiWorld) => {
  await world.page.getByRole('tab', { name: '表与字段' }).click()
  await world.page
    .getByRole('list', { name: '表', exact: true })
    .getByRole('button', { name: /uploaded_data/ })
    .click()
  await world.page.getByRole('button', { name: '预览数据' }).click()
  return world.page.getByRole('table', { name: '数据预览' })
}

Then('the preview should contain {string}', async function (this: BiWorld, text: string) {
  await expect(await previewData(this)).toContainText(text)
})

When('I replace the file with a GBK encoded CSV', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '更新文件' }).click()
  const update = this.page.getByRole('form', { name: '更新文件' })
  await update.getByLabel('更新方式').selectOption('REPLACE')
  await update.getByRole('checkbox', { name: '我确认替换全部原数据' }).check()
  await update.getByLabel('选择更新文件').setInputFiles({
    name: 'gbk.csv',
    mimeType: 'text/csv',
    // 设备,入流量,出流量,合计 / 防火墙,30,42,72 in GBK
    buffer: Buffer.from(
      'c9e8b1b82cc8ebc1f7c1bf2cb3f6c1f7c1bf2cbacfbcc60ab7c0bbf0c7bd2c33302c34322c3732',
      'hex',
    ),
  })
  await update.getByRole('button', { name: '确认覆盖' }).click()
  await expect(this.page.getByText('文件已更新，共 1 行数据')).toBeVisible()
})

When('I restore the previous version of the file', async function (this: BiWorld) {
  await this.page.getByRole('tab', { name: '历史版本' }).click()
  const row = this.page
    .getByRole('table', { name: '历史版本' })
    .getByRole('row', { name: /device-traffic\.xlsx/ })
  await row.getByRole('button', { name: '恢复' }).click()
  const dialog = this.page.getByRole('dialog', { name: '恢复文件版本' })
  await expect(dialog).toContainText('device-traffic.xlsx')
  await expect(dialog).toContainText('当前内容会保留')
  await dialog.getByRole('button', { name: '确认恢复' }).click()
  await expect(this.page.getByText('已恢复历史版本，共 2 行数据')).toBeVisible()
})

Then(
  'I can locate a field across tables in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    const previews: string[] = []
    page.on('request', (r) => {
      if (r.url().includes('/warehouse/preview')) previews.push(r.url())
    })
    await page.setViewportSize({ width: 1440, height: 900 })
    await useTheme(page, theme)
    await openTab(this, '数据源')
    await openSourceDetails(page, '演示数仓')
    await expect(page.getByRole('table', { name: '字段', exact: true })).toBeVisible()
    await page
      .getByRole('list', { name: '表', exact: true })
      .getByRole('button', { name: /fct_trade_di/ })
      .click()
    await expect(page.getByRole('cell', { name: 'pay_amount', exact: true })).toBeVisible()
    await page.screenshot({ path: 'cucumber-report/source-' + theme + '.png' })
    await page.getByRole('button', { name: '跨表搜索' }).click()
    const search = page.getByRole('searchbox', { name: '搜索所有表的字段' })
    await search.fill('no_such_column_123')
    await expect(page.getByText(/没有匹配的字段/)).toBeVisible()
    await search.fill('REGION_CODE')
    const hits = page.getByRole('table', { name: '跨表搜索结果' })
    await expect(hits).toContainText('fct_trade_di')
    await expect(hits).toContainText('fct_inventory_di')
    const type = page.getByRole('combobox', { name: '字段类型' })
    await type.selectOption({ index: 1 })
    const trade = hits.getByRole('row').filter({ hasText: 'fct_trade_di' })
    await expect(trade).toContainText('region_code')
    await page.screenshot({ path: 'cucumber-report/search-' + theme + '.png' })
    await trade.getByRole('button', { name: '定位字段' }).click()
    await expect(page.getByRole('heading', { name: 'fct_trade_di' })).toBeVisible()
    await expect(page.locator('tr.bi-ds-match')).toContainText('region_code')
    await page.getByRole('tab', { name: '概览' }).click()
    await expect(page.getByRole('heading', { name: '最近动态' })).toBeVisible()
    await expect(page.getByRole('heading', { name: '连接状态' })).toBeVisible()
    await page.screenshot({ path: 'cucumber-report/overview-' + theme + '.png' })
    await page.getByRole('button', { name: /fct_inventory_di/ }).click()
    await expect(page.getByRole('cell', { name: 'stock_qty', exact: true })).toBeVisible()
    await page.setViewportSize({ width: 390, height: 844 })
    await expect(page.getByRole('heading', { name: 'fct_inventory_di' })).toBeVisible()
    await expect(page.getByRole('cell', { name: 'stock_qty', exact: true })).toBeInViewport()
    const directory = page.getByRole('button', { name: /表目录/ })
    await directory.click()
    await expect(page.getByRole('searchbox', { name: '搜索表', exact: true })).toBeVisible()
    await directory.click()
    await page.screenshot({ path: 'cucumber-report/phone-' + theme + '.png', fullPage: true })
    await page.getByRole('button', { name: '跨表搜索' }).click()
    await expect(search).toHaveValue('REGION_CODE')
    await expect(hits).toContainText('fct_inventory_di')
    expect(previews).toEqual([])
    expect(errors).toEqual([])
  },
)
