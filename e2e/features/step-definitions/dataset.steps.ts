import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const fieldRow = (w: BiWorld, column: string) =>
  w.page.locator('table.fields tbody tr', {
    has: w.page.locator('td:first-child .mono', { hasText: new RegExp(`^${column}$`) }),
  })

When(
  'I create a dataset {string} with key {string} from the table {string}',
  async function (this: BiWorld, name: string, key: string, table: string) {
    await this.page.getByRole('button', { name: '新建数据集' }).click()
    const form = this.page.getByRole('form', { name: '新建数据集' })
    await form.getByRole('radio', { name: new RegExp(`^${table}`) }).check()
    await form.getByLabel('名称', { exact: true }).fill(name)
    await form.getByLabel('标识', { exact: true }).fill(key)
    await form.getByRole('button', { name: '创建并开始建模' }).click()
    await expect(this.page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
    await expect(this.page.getByRole('heading', { level: 2 })).toContainText('草稿')
  },
)

When('I open the editor tab {string}', async function (this: BiWorld, tab: string) {
  await this.page.getByRole('tab', { name: new RegExp(`^${tab}`) }).click()
})

Then(
  'the field {string} should have sensitivity {string}',
  async function (this: BiWorld, column: string, level: string) {
    await this.page.getByRole('tab', { name: /^字段/ }).click()
    await expect(this.page.getByLabel(`${column} 敏感级别`)).toHaveValue(
      String(['公开', '内部', '敏感', '机密'].indexOf(level)),
    )
    await expect(fieldRow(this, column)).toContainText('疑似个人信息')
  },
)

Then('the field {string} should be hidden', async function (this: BiWorld, column: string) {
  await expect(this.page.getByLabel(`隐藏 ${column}`)).toBeChecked()
})

When('I add the lookup table {string}', async function (this: BiWorld, table: string) {
  await this.page.getByRole('tab', { name: '表关系' }).click()
  await this.page.getByRole('button', { name: '添加关联表' }).click()
  const dialog = this.page.getByRole('dialog', { name: '添加关联表' })
  await dialog.getByRole('radio', { name: new RegExp(`^${table}`) }).check()
  await expect(dialog.getByLabel('维表列 1')).not.toHaveValue('')
  await dialog.getByRole('button', { name: '确定并检查' }).click()
  await expect(dialog).toBeHidden()
})

const joinRow = (w: BiWorld, table: string) =>
  w.page.getByRole('table', { name: '关联表' }).getByRole('row', { name: new RegExp(table) })

Then('the join {string} should pass its check', async function (this: BiWorld, table: string) {
  await expect(joinRow(this, table)).toContainText('键唯一 · 匹配率 100.0%', { timeout: 20_000 })
})

Then(
  'the join {string} should fail its check with {string}',
  async function (this: BiWorld, table: string, text: string) {
    await expect(joinRow(this, table)).toContainText(text, { timeout: 20_000 })
  },
)

When(
  'I add a metric {string} with key {string} that sums {string}',
  async function (this: BiWorld, name: string, key: string, field: string) {
    await this.page.getByRole('tab', { name: /^指标/ }).click()
    await this.page.getByRole('button', { name: '新建指标' }).click()
    const form = this.page.getByRole('form', { name: '新建指标' })
    await form.getByLabel('名称', { exact: true }).fill(name)
    await form.getByLabel('标识', { exact: true }).fill(key)
    await form.getByLabel('聚合方式', { exact: true }).selectOption('SUM')
    const select = form.getByLabel('统计字段', { exact: true })
    const value = await select.locator('option', { hasText: field }).first().getAttribute('value')
    await select.selectOption(value ?? '')
  },
)

When('I try the metric over the last 7 days', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '试算最近 7 天' }).click()
})

Then('the trial should show {int} days', async function (this: BiWorld, days: number) {
  const rows = this.page.getByRole('table', { name: '试算数据' }).locator('tbody tr')
  await expect(rows).toHaveCount(days, { timeout: 20_000 })
})

When('I confirm the metric', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '确定', exact: true }).click()
  await expect(this.page.getByRole('table', { name: '指标' })).toBeVisible()
})

When('I start publishing the dataset', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '发布', exact: true }).click()
  await expect(this.page.getByRole('dialog', { name: '发布数据集' })).toBeVisible({
    timeout: 20_000,
  })
})

When('I publish the dataset', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '发布', exact: true }).click()
  const dialog = this.page.getByRole('dialog', { name: '发布数据集' })
  await expect(dialog).toContainText('检查通过', { timeout: 20_000 })
  const impact = dialog.getByRole('region', { name: '影响范围' })
  await impact.getByRole('button', { name: '查看影响范围' }).click()
  await expect(impact).toContainText('语义版本', { timeout: 15_000 })
  await expect(impact.getByRole('region', { name: '依赖关系图' })).toBeVisible()
  await dialog.getByRole('button', { name: '确认发布' }).click()
})

Then('the dataset should be published', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog', { name: '发布数据集' })
  await expect(dialog).toContainText('发布成功', { timeout: 20_000 })
  await expect(dialog).toContainText('首次发布')
})

When('I ask the suggested question {string}', async function (this: BiWorld, question: string) {
  await this.page
    .getByRole('dialog', { name: '发布数据集' })
    .getByRole('button', { name: question })
    .click()
  await expect(this.page.getByRole('textbox', { name: '问题', exact: true })).toHaveValue(question)
  await this.page.getByRole('button', { name: '发送' }).click()
})

Then('publishing should be blocked by {string}', async function (this: BiWorld, text: string) {
  const dialog = this.page.getByRole('dialog', { name: '发布数据集' })
  await expect(dialog.getByRole('alert')).toContainText('需要先解决')
  await expect(dialog.getByRole('list', { name: '检查结果' })).toContainText(text)
  await expect(dialog.getByRole('button', { name: '确认发布' })).toBeDisabled()
})

When('I preview the dataset', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '预览数据' }).click()
  await expect(this.page.getByRole('table', { name: '数据预览' })).toBeVisible({ timeout: 20_000 })
})

Then(
  'the dataset column {string} should be masked',
  async function (this: BiWorld, column: string) {
    const preview = this.page.getByRole('table', { name: '数据预览' })
    const headers = await preview.getByRole('columnheader').allTextContents()
    const index = headers.findIndex((h) => h.endsWith(column))
    expect(index).toBeGreaterThanOrEqual(0)
    const value = await preview.getByRole('row').nth(1).getByRole('cell').nth(index).textContent()
    expect(value).toBe('******')
    await expect(this.page.getByText(/^已脱敏：/)).toBeVisible()
  },
)

When('I open the dataset {string}', async function (this: BiWorld, name: string) {
  const page = this.page
  await page.getByLabel('搜索数据集', { exact: true }).fill(name)
  const split = page.getByRole('button', { name: '分栏查阅', exact: true })
  const previewFirst = (await split.getAttribute('aria-pressed')) === 'true'
  await page
    .getByRole('table', { name: '数据集', exact: true })
    .getByRole('button', { name, exact: true })
    .click()
  if (previewFirst) {
    const preview = page.getByRole('region', { name: '数据集预览' })
    await expect(preview).toContainText(name)
    await preview.getByRole('button', { name: /^(进入建模|查看模型)$/ }).click()
  }
  await expect(page.getByRole('tablist', { name: '数据集编辑' })).toBeVisible()
  await expect(this.page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
})

Then('I should be told the dataset is managed in code', async function (this: BiWorld) {
  await expect(this.page.getByText('由代码仓库中的语义模型文件管理')).toBeVisible()
  await expect(this.page.getByRole('heading', { level: 2 })).toContainText('代码管理')
})

Then('I should not be offered to publish it', async function (this: BiWorld) {
  await expect(this.page.getByRole('button', { name: '发布', exact: true })).toHaveCount(0)
  await expect(this.page.getByRole('button', { name: '删除', exact: true })).toHaveCount(0)
  await expect(this.page.getByLabel('dt 显示名')).toHaveCount(0)
})

Then('I should be refused access to datasets', async function (this: BiWorld) {
  await expect(this.page.getByRole('alert')).toContainText('数据管理员')
  await expect(this.page.getByRole('button', { name: '新建数据集' })).toHaveCount(0)
})

When('I start a dataset from this table', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '新建数据集', exact: true }).click()
  await expect(
    this.page.getByRole('navigation', { name: '企业导航' }).getByRole('button', { name: '数据集' }),
  ).toHaveAttribute('aria-current', 'page')
})

Then(
  'the new dataset form should have the table {string} and key {string}',
  async function (this: BiWorld, table: string, key: string) {
    const form = this.page.getByRole('form', { name: '新建数据集' })
    await expect(form.getByRole('radio', { name: new RegExp(`^${table}`) })).toBeChecked()
    await expect(form.getByLabel('标识', { exact: true })).toHaveValue(key)
  },
)
