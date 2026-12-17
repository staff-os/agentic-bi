import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const DATA_TIMEOUT = 20_000

const config = (w: BiWorld): Locator => w.page.getByRole('form', { name: '配置' })
const result = (w: BiWorld): Locator => w.page.getByRole('region', { name: '分析结果' })
const detailRows = (w: BiWorld): Locator =>
  result(w).getByRole('table', { name: '明细表' }).locator('tbody tr')
const field = (w: BiWorld, name: string): Locator =>
  w.page
    .getByRole('complementary', { name: '字段' })
    .getByRole('listitem')
    .filter({ has: w.page.getByRole('button', { name: `添加行维度 ${name}`, exact: true }) })

/** The value cell of the first row whose first cell is the given dimension value. */
const valueOf = (w: BiWorld, first: string): Locator =>
  detailRows(w)
    .filter({ has: w.page.locator('td:first-child', { hasText: first }) })
    .locator('td')
    .nth(1)

When('I start a new analysis', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '+ 新建分析' }).click()
  await expect(config(this)).toBeVisible()
})

When('I add the metric {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: `添加指标 ${name}`, exact: true }).click()
})

When('I add the row dimension {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: `添加行维度 ${name}`, exact: true }).click()
})

When('I set the column dimension {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: `设为列维度 ${name}`, exact: true }).click()
})

When('I remove {string} from the analysis', async function (this: BiWorld, name: string) {
  await config(this)
    .getByRole('button', { name: `移除 ${name}`, exact: true })
    .click()
})

When('I set the analysis time range to {string}', async function (this: BiWorld, label: string) {
  await config(this).getByLabel('范围').selectOption({ label })
})

When('I set the analysis grain to {string}', async function (this: BiWorld, label: string) {
  await config(this).getByLabel('粒度').selectOption({ label })
})

When(
  'I add the analysis filter {string} with the value {string}',
  async function (this: BiWorld, dimension: string, value: string) {
    await config(this).getByLabel('添加筛选').selectOption({ label: dimension })
    await config(this)
      .getByRole('group', { name: `${dimension} 的取值` })
      .getByRole('checkbox', { name: value, exact: true })
      .check()
  },
)

When('I run the analysis', async function (this: BiWorld) {
  await config(this).getByRole('button', { name: '查询', exact: true }).click()
  await expect(config(this).getByRole('button', { name: '查询', exact: true })).toBeEnabled({
    timeout: DATA_TIMEOUT,
  })
  await expect(result(this)).toBeVisible()
  await expect(this.page.getByRole('alert')).toHaveCount(0)
})

Then('the analysis table should list in any order:', async function (this: BiWorld, table) {
  const expected = (table.raw() as string[][]).map((r) => r[0] ?? '').sort()
  await expect
    .poll(async () => (await detailRows(this).locator('td:first-child').allTextContents()).sort(), {
      timeout: DATA_TIMEOUT,
    })
    .toEqual(expected)
})

When('I remember the analysis value of {string}', async function (this: BiWorld, first: string) {
  const value = (await valueOf(this, first).textContent()) ?? ''
  expect(value).not.toBe('')
  this.notes.set(`analysis:${first}`, value)
})

Then(
  'the analysis value of {string} should have changed',
  async function (this: BiWorld, first: string) {
    await expect(valueOf(this, first)).not.toHaveText(this.notes.get(`analysis:${first}`) ?? '', {
      timeout: DATA_TIMEOUT,
    })
  },
)

Then('the chart picker should suggest {string}', async function (this: BiWorld, chart: string) {
  await expect(
    result(this)
      .getByRole('group', { name: '图表类型' })
      .getByRole('button', { name: `自动（${chart}）`, exact: true }),
  ).toBeVisible()
})

When('I choose the chart {string}', async function (this: BiWorld, chart: string) {
  const button = result(this)
    .getByRole('group', { name: '图表类型' })
    .getByRole('button', { name: chart, exact: true })
  await button.click()
  await expect(button).toHaveAttribute('aria-pressed', 'true')
})

Then(
  'the pivot table should have the column {string}',
  async function (this: BiWorld, col: string) {
    await expect(
      result(this)
        .getByRole('table', { name: '交叉表' })
        .getByRole('columnheader', { name: new RegExp(`^${col}`) }),
    ).toBeVisible()
  },
)

Then(
  'the field {string} should be unavailable because {string}',
  async function (this: BiWorld, name: string, reason: string) {
    const item = field(this, name)
    await expect(item.getByRole('button', { name: `添加行维度 ${name}` })).toBeDisabled()
    await expect(item).toContainText(reason)
  },
)

Then('the field {string} should be available', async function (this: BiWorld, name: string) {
  await expect(field(this, name).getByRole('button', { name: `添加行维度 ${name}` })).toBeEnabled()
})

When('I pick {string} in the chart', async function (this: BiWorld, value: string) {
  await result(this)
    .getByRole('group', { name: '点击取值联动或下钻' })
    .getByRole('button', { name: value, exact: true })
    .click()
  await expect(result(this).getByRole('group', { name: `对「${value}」的操作` })).toBeVisible()
})

When('I choose {string} from the value menu', async function (this: BiWorld, action: string) {
  await result(this)
    .getByRole('group', { name: /^对「/ })
    .getByRole('button', { name: action, exact: true })
    .click()
})

When('I undo the analysis change', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '撤销', exact: true }).click()
})

When(
  'I save the analysis as {string} shared with everyone',
  async function (this: BiWorld, title: string) {
    await this.page.getByRole('button', { name: '保存', exact: true }).click()
    const dialog = this.page.getByRole('dialog', { name: '保存分析' })
    await dialog.getByLabel('标题').fill(title)
    await dialog.getByRole('checkbox', { name: /共享给本租户/ }).check()
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
  },
)

When('I open the save analysis dialog', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '保存', exact: true }).click()
  await expect(this.page.getByRole('dialog', { name: '保存分析' })).toBeVisible()
})

When('I open the shared analysis {string}', async function (this: BiWorld, title: string) {
  await this.page.getByRole('tab', { name: '共享给我的' }).click()
  await this.page
    .getByRole('table', { name: '共享给我的分析' })
    .getByRole('button', { name: title, exact: true })
    .click()
  await expect(config(this)).toBeVisible()
})

Then('I should only be able to save the analysis as a copy', async function (this: BiWorld) {
  await expect(this.page.getByRole('button', { name: '另存为', exact: true })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '保存', exact: true })).toHaveCount(0)
})

When('I open the answer in analysis', async function (this: BiWorld) {
  await this.page
    .getByRole('region', { name: '回答' })
    .last()
    .getByRole('button', { name: '在分析中打开' })
    .click({ timeout: 30_000 })
  await expect(config(this)).toBeVisible({ timeout: DATA_TIMEOUT })
})

When(
  'I add the analysis to the new dashboard {string}',
  async function (this: BiWorld, title: string) {
    await this.page.getByRole('button', { name: '添加到看板', exact: true }).click()
    const dialog = this.page.getByRole('dialog', { name: '添加到看板' })
    await dialog.getByRole('radio', { name: '新建看板' }).check()
    await dialog.getByLabel('新看板名称').fill(title)
    await dialog.getByRole('button', { name: '添加', exact: true }).click()
    await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
  },
)
