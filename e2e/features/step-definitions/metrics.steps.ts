import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const DATA_TIMEOUT = 20_000

const editor = (w: BiWorld): Locator => w.page.getByRole('region', { name: /^修改口径/ })

const definition = (w: BiWorld): Locator =>
  w.page.getByRole('tabpanel').locator('.definition-text').first()

When('I open the metric {string}', async function (this: BiWorld, name: string) {
  await this.page
    .getByRole('table', { name: '指标' })
    .getByRole('button', { name, exact: true })
    .click()
  await expect(this.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
})

When('I open the metric tab {string}', async function (this: BiWorld, tab: string) {
  await this.page
    .getByRole('tablist', { name: '指标详情' })
    .getByRole('tab', { name: new RegExp(`^${tab}`) })
    .click()
})

Then('the metric definition should read {string}', async function (this: BiWorld, text: string) {
  await expect(definition(this)).toContainText(text, { timeout: DATA_TIMEOUT })
})

Then(
  'the metric definition should not read {string}',
  async function (this: BiWorld, text: string) {
    await expect(definition(this)).toBeVisible()
    await expect(definition(this)).not.toContainText(text, { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the version {string} should be {string}',
  async function (this: BiWorld, version: string, status: string) {
    const row = this.page
      .getByRole('table', { name: '版本' })
      .getByRole('row')
      .filter({ has: this.page.getByRole('cell', { name: version, exact: true }) })
    await expect(row).toContainText(status)
  },
)

Then('I should not be offered to change the caliber', async function (this: BiWorld) {
  await expect(this.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '修改口径' })).toHaveCount(0)
})

When('I start changing the caliber', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '修改口径' }).click()
  await expect(editor(this)).toBeVisible()
})

When('I delete the caliber draft v{int}', async function (this: BiWorld, version: number) {
  await this.page.getByRole('button', { name: `继续修改 v${version}` }).click()
  await editor(this).getByRole('button', { name: '删除草稿' }).click()
  await expect(this.page.getByText(`已删除草稿 v${version}`)).toBeVisible()
})

When(
  'I add the filter {string} {string} {string}',
  async function (this: BiWorld, field: string, op: string, value: string) {
    await editor(this).getByRole('button', { name: '+ 添加条件' }).click()
    const row = editor(this)
      .getByRole('group', { name: /^过滤条件 / })
      .last()
    await row.getByRole('combobox', { name: '过滤字段' }).selectOption({ label: field })
    await row.getByRole('combobox', { name: '比较方式' }).selectOption({ label: op })
    await row.getByLabel('取值').fill(value)
  },
)

When('I give the reason {string}', async function (this: BiWorld, reason: string) {
  await editor(this).getByLabel('变更原因（必填）').fill(reason)
})

When('I run the test comparison', async function (this: BiWorld) {
  await editor(this).getByRole('button', { name: '试算对比' }).click()
})

Then('I should see the test comparison by week', async function (this: BiWorld) {
  const table = this.page.getByRole('table', { name: '试算对比' })
  await expect(table).toBeVisible({ timeout: DATA_TIMEOUT })
  // Eight weeks plus the header row.
  await expect(table.getByRole('row')).toHaveCount(9)
})

When('I submit the change for review', async function (this: BiWorld) {
  await editor(this).getByRole('button', { name: '提交评审' }).click()
  await expect(this.page.getByRole('status').filter({ hasText: '评审' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

Then('I should not be offered to approve the change', async function (this: BiWorld) {
  await expect(this.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '批准并生效' })).toHaveCount(0)
})

When('I review {string} v{int}', async function (this: BiWorld, metric: string, version: number) {
  await this.page.getByRole('button', { name: `评审「${metric}」v${version}` }).click()
  await expect(
    this.page.getByRole('region', { name: new RegExp(`v${version} 待评审`) }),
  ).toBeVisible()
})

When('I approve the change', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '批准并生效' }).click()
  await expect(this.page.getByRole('status').filter({ hasText: '已批准' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

When(
  'I reject the change with the comment {string}',
  async function (this: BiWorld, comment: string) {
    await this.page.getByLabel('评审意见（驳回时必填）').fill(comment)
    await this.page.getByRole('button', { name: '驳回' }).click()
    await expect(this.page.getByRole('status').filter({ hasText: '已驳回' })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
  },
)

When(
  'I roll the metric back with the reason {string}',
  async function (this: BiWorld, reason: string) {
    await this.page.getByRole('button', { name: /^回滚到 v/ }).click()
    const box = this.page.getByRole('dialog', { name: '回滚口径' })
    await box.getByLabel('回滚原因（必填）').fill(reason)
    await box.getByRole('button', { name: '确认回滚' }).click()
  },
)

When(
  'I create the composite metric {string} with key {string} as {string} because {string}',
  async function (this: BiWorld, name: string, key: string, expr: string, reason: string) {
    await this.page.getByRole('button', { name: '+ 新建复合指标' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建复合指标' })
    await dialog.getByLabel('名称').fill(name)
    await dialog.getByLabel('标识').fill(key)
    await dialog.getByLabel('表达式').fill(expr)
    await dialog.getByLabel('新建原因（提交时必填）').fill(reason)
    await dialog.getByRole('button', { name: '提交评审' }).click()
    await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the metric {string} should await review as a new metric',
  async function (this: BiWorld, name: string) {
    const heading = this.page.getByRole('heading', { level: 2 }).filter({ hasText: name })
    await expect(heading).toContainText('待评审（新指标）', { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the answer should be computed from {string}',
  async function (this: BiWorld, caliber: string) {
    const answer = this.page.getByRole('region', { name: '回答' }).last()
    await expect(answer.locator('.lineage')).toContainText(caliber)
  },
)

When('I start creating a composite metric', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '+ 新建复合指标' }).click()
  await expect(this.page.getByRole('dialog', { name: '新建复合指标' })).toBeVisible()
})
