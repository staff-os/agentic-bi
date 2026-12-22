import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const correction = (w: BiWorld) => w.page.getByRole('dialog', { name: '修正为已验证问句' })

const entry = (w: BiWorld, question: string) =>
  w.page
    .getByRole('table', { name: '已验证问句' })
    .getByRole('row')
    .filter({ has: w.page.getByRole('cell', { name: question, exact: true }) })

When(
  'I correct the question {string} to {string}',
  async function (this: BiWorld, asked: string, corrected: string) {
    await this.page
      .getByRole('button', { name: `修正「${asked}」` })
      .first()
      .click()
    const dialog = correction(this)
    await expect(dialog.getByRole('button', { name: '确认并发布' })).toBeDisabled()
    await dialog.getByLabel('修正后的问句').fill(corrected)
    await dialog.getByRole('button', { name: '解析并试算' }).click()
  },
)

Then(
  'the trial should have {int} rows and be understood as {string}',
  async function (this: BiWorld, rows: number, condition: string) {
    const trial = correction(this).getByRole('region', { name: '试算结果' })
    await expect(trial).toContainText(condition)
    await expect(trial.getByRole('table', { name: '查询结果' }).locator('tbody tr')).toHaveCount(
      rows,
    )
  },
)

When('I publish the correction', async function (this: BiWorld) {
  const dialog = correction(this)
  await expect(dialog.getByRole('checkbox', { name: /提问人的原话/ })).toBeChecked()
  await dialog.getByRole('button', { name: '确认并发布' }).click()
  await expect(dialog).toBeHidden()
  await expect(this.page.getByRole('status').filter({ hasText: '已发布：' })).toBeVisible()
})

Then(
  'the verified question {string} should be {string}',
  async function (this: BiWorld, question: string, status: string) {
    await expect(entry(this, question)).toContainText(status)
  },
)

When('I disable the verified question {string}', async function (this: BiWorld, question: string) {
  await entry(this, question)
    .getByRole('button', { name: `停用「${question}」` })
    .click()
})

Then(
  'the answer should come from the verified question {string}',
  async function (this: BiWorld, question: string) {
    await expect(this.page.locator('.turn').last()).toContainText(`命中已验证查询「${question}」`, {
      timeout: 30_000,
    })
  },
)
