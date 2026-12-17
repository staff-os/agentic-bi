import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const calcDialog = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: /计算字段/ })
const groupDialog = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: /分组字段/ })
const openDialog = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: /(计算|分组)字段/ })

When('I open the calculated field dialog', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '+ 计算字段' }).click()
  await expect(calcDialog(this)).toBeVisible()
})

When('I open the group field dialog', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '+ 分组字段' }).click()
  await expect(groupDialog(this)).toBeVisible()
})

When(
  'I start a calculated field {string} with key {string} and the expression {string}',
  async function (this: BiWorld, name: string, key: string, expression: string) {
    await this.page.getByRole('button', { name: '+ 计算字段' }).click()
    const dialog = calcDialog(this)
    await dialog.getByLabel('标识', { exact: true }).fill(key)
    await dialog.getByLabel('显示名', { exact: true }).fill(name)
    await dialog.getByLabel('表达式', { exact: true }).fill(expression)
  },
)

When('I change the expression to {string}', async function (this: BiWorld, expression: string) {
  await calcDialog(this).getByLabel('表达式', { exact: true }).fill(expression)
})

When('I check the expression', async function (this: BiWorld) {
  await calcDialog(this).getByRole('button', { name: '检查', exact: true }).click()
})

Then(
  'the expression check should fail with {string}',
  async function (this: BiWorld, text: string) {
    await expect(calcDialog(this).getByRole('alert')).toContainText(text, { timeout: 20_000 })
  },
)

Then(
  'the expression check should pass with the type {string}',
  async function (this: BiWorld, type: string) {
    const status = calcDialog(this).getByRole('status')
    await expect(status).toContainText(`结果类型：${type}`, { timeout: 20_000 })
    await expect(status).toContainText('示例值：')
  },
)

When('I save the field', async function (this: BiWorld) {
  const dialog = openDialog(this)
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog).toBeHidden({ timeout: 20_000 })
})

Then(
  'the field {string} should be marked {string} and computed as {string}',
  async function (this: BiWorld, key: string, tag: string, summary: string) {
    const row = this.page.locator('table.fields tbody tr', {
      has: this.page.locator('td:first-child .mono', { hasText: new RegExp(`^${key}$`) }),
    })
    await expect(row.locator('.tag')).toHaveText(tag)
    await expect(row).toContainText(summary)
  },
)

When(
  'I start a group field {string} with key {string} from {string}',
  async function (this: BiWorld, name: string, key: string, source: string) {
    await this.page.getByRole('button', { name: '+ 分组字段' }).click()
    const dialog = groupDialog(this)
    await dialog.getByLabel('标识', { exact: true }).fill(key)
    await dialog.getByLabel('显示名', { exact: true }).fill(name)
    await dialog.getByLabel('来源字段', { exact: true }).selectOption({ label: source })
  },
)

When('I read the values of the source field', async function (this: BiWorld) {
  const dialog = groupDialog(this)
  await dialog.getByRole('button', { name: /读取取值/ }).click()
  await expect(dialog.getByRole('checkbox')).not.toHaveCount(0, { timeout: 20_000 })
})

When(
  'I put {string} and {string} in the group {string}',
  async function (this: BiWorld, a: string, b: string, group: string) {
    const dialog = groupDialog(this)
    await dialog.getByLabel('第 1 组的组名').fill(group)
    const first = dialog.getByRole('list', { name: '分组' }).getByRole('listitem').first()
    await first.getByRole('checkbox', { name: a, exact: true }).check()
    await first.getByRole('checkbox', { name: b, exact: true }).check()
  },
)

When(
  'I add a group {string} with {string}',
  async function (this: BiWorld, group: string, value: string) {
    const dialog = groupDialog(this)
    await dialog.getByRole('button', { name: '+ 添加分组' }).click()
    const items = dialog.getByRole('list', { name: '分组' }).getByRole('listitem')
    const n = await items.count()
    await dialog.getByLabel(`第 ${n} 组的组名`).fill(group)
    await items.last().getByRole('checkbox', { name: value, exact: true }).check()
  },
)

When('I preview the groups', async function (this: BiWorld) {
  await groupDialog(this).getByRole('button', { name: '预览', exact: true }).click()
})

Then('the group preview should list {string}', async function (this: BiWorld, group: string) {
  await expect(groupDialog(this).getByRole('status')).toContainText(`${group} `, {
    timeout: 20_000,
  })
})

When('I try to delete the field {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: `删除字段「${name}」` }).click()
})

Then(
  'I should be told {string} is used by {string}',
  async function (this: BiWorld, name: string, user: string) {
    await expect(this.page.getByRole('alert')).toContainText(`「${name}」被${user}使用，不能删除`)
  },
)

When('I close the publish dialog', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog', { name: '发布数据集' })
  await dialog.getByRole('button', { name: '完成', exact: true }).click()
  await expect(dialog).toBeHidden()
})
