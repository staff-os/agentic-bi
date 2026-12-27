import { Then, When, type DataTable } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const panel = (w: BiWorld) => w.page.getByRole('region', { name: '节假日安排', exact: true })
const dialog = (w: BiWorld) => w.page.getByRole('dialog', { name: /节假日/ })
const row = (w: BiWorld, year: number) =>
  panel(w)
    .getByRole('row')
    .filter({ has: w.page.getByRole('cell', { name: String(year), exact: true }) })

Then(
  'I should be asked for other dates instead of {string}',
  async function (this: BiWorld, words: string) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText(words, { timeout: 15_000 })
    await expect(card).toContainText('请改选时间范围')
  },
)

When(
  'I import the holidays of {int} as {string}',
  async function (this: BiWorld, year: number, days: string) {
    await panel(this).getByRole('button', { name: '导入节假日' }).click()
    await dialog(this).getByLabel('年份').fill(String(year))
    await dialog(this).getByLabel('放假和调休安排').fill(days)
    await dialog(this).getByRole('button', { name: '保存' }).click()
  },
)

Then(
  'the holiday import should be refused because {string}',
  async function (this: BiWorld, why: string) {
    await expect(dialog(this).getByRole('alert')).toContainText(why)
  },
)

When('I correct the holidays to:', async function (this: BiWorld, days: DataTable) {
  const lines = days.raw().map((r) => r[0])
  await dialog(this).getByLabel('放假和调休安排').fill(lines.join('\n'))
  await dialog(this).getByRole('button', { name: '保存' }).click()
})

Then(
  'the holidays of {int} should read {string}',
  async function (this: BiWorld, year: number, summary: string) {
    await expect(dialog(this)).toHaveCount(0)
    await expect(row(this, year)).toContainText(summary)
  },
)

Then('I should not be able to change the holidays', async function (this: BiWorld) {
  await expect(row(this, 2026)).toBeVisible()
  await expect(panel(this).getByRole('button')).toHaveCount(0)
})

When('I remove the holidays of {int}', async function (this: BiWorld, year: number) {
  await row(this, year)
    .getByRole('button', { name: `删除 ${year} 年节假日`, exact: true })
    .click()
  const dialog = this.page.getByRole('dialog', { name: '删除节假日安排' })
  await expect(dialog).toContainText(`${year} 年节假日`)
  await dialog.getByRole('button', { name: '确认删除' }).click()
  await expect(row(this, year)).toHaveCount(0)
})

Then('no holidays should be imported', async function (this: BiWorld) {
  await expect(panel(this)).toContainText('还没有导入')
})
