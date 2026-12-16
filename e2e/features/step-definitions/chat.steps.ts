import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const ANSWER_TIMEOUT = 30_000

When('I ask {string}', async function (this: BiWorld, question: string) {
  const input = this.page.getByRole('textbox', { name: '问题', exact: true })
  await input.fill(question)
  await expect(this.page.getByRole('button', { name: '发送' })).toBeEnabled()
  await this.page.getByRole('button', { name: '发送' }).click()
  await expect(this.page.locator('.bubble.user', { hasText: question }).last()).toBeVisible()
})

Then(
  'I should get an answer table with the column {string}',
  async function (this: BiWorld, column: string) {
    const answer = this.page.getByRole('region', { name: '回答' }).last()
    await expect(answer).toBeVisible({ timeout: ANSWER_TIMEOUT })
    await expect(
      answer.getByRole('table', { name: '查询结果' }).getByRole('columnheader', { name: column }),
    ).toBeVisible()
  },
)

Then('the answer should only contain the rows:', async function (this: BiWorld, table) {
  const expected = (table.raw() as string[][]).map((r) => r[0])
  const rows = this.page
    .getByRole('region', { name: '回答' })
    .last()
    .getByRole('table')
    .locator('tbody tr')
  await expect(rows).toHaveCount(expected.length)
  for (const [i, value] of expected.entries()) {
    await expect(rows.nth(i).locator('td').first()).toHaveText(value ?? '')
  }
})

Then(
  'the answer should state the caliber {string}',
  async function (this: BiWorld, caliber: string) {
    await expect(
      this.page.getByRole('region', { name: '回答' }).last().getByText(`口径：${caliber}`),
    ).toBeVisible()
  },
)

Then('I should see a chart', async function (this: BiWorld) {
  await expect(
    this.page.getByRole('region', { name: '回答' }).last().getByRole('img', { name: /图表/ }),
  ).toBeVisible()
})

Then('I should see an analysis plan waiting for confirmation', async function (this: BiWorld) {
  const plan = this.page.getByRole('region', { name: '分析计划' }).last()
  await expect(plan).toBeVisible({ timeout: ANSWER_TIMEOUT })
  await expect(plan.getByRole('button', { name: '确认并执行' })).toBeEnabled()
  await expect(this.page.getByRole('region', { name: '分析报告' })).toHaveCount(0)
})

When('I confirm the plan', async function (this: BiWorld) {
  await this.page
    .getByRole('region', { name: '分析计划' })
    .last()
    .getByRole('button', { name: '确认并执行' })
    .click()
})

Then('every plan step should finish', async function (this: BiWorld) {
  const plan = this.page.getByRole('region', { name: '分析计划' }).last()
  await expect(plan.locator('li[data-status="DONE"]').first()).toBeVisible({
    timeout: ANSWER_TIMEOUT,
  })
  await expect(plan.locator('li[data-status="TODO"], li[data-status="RUNNING"]')).toHaveCount(0, {
    timeout: ANSWER_TIMEOUT,
  })
})

Then(
  'I should see a report whose conclusion mentions {string}',
  async function (this: BiWorld, text: string) {
    const report = this.page.getByRole('region', { name: '分析报告' }).last()
    await expect(report).toBeVisible({ timeout: ANSWER_TIMEOUT })
    await expect(report.locator('.conclusion')).toContainText(text)
  },
)

Then('the report should be reviewed with credibility shown', async function (this: BiWorld) {
  const review = this.page.getByRole('region', { name: '审查结论' }).last()
  await expect(review).toBeVisible({ timeout: ANSWER_TIMEOUT })
  await expect(review).toContainText(/可信度 (高|中|低)/)
})

Then('I should be told the proposal awaits a data steward', async function (this: BiWorld) {
  await expect(this.page.getByRole('status').filter({ hasText: '口径沉淀卡片' })).toBeVisible({
    timeout: ANSWER_TIMEOUT,
  })
})

Then(
  'the conversation should be restored with the question {string}',
  async function (this: BiWorld, q: string) {
    await this.page
      .getByRole('navigation', { name: '会话列表' })
      .getByRole('button', { name: q })
      // Newest first: the session this scenario created.
      .first()
      .click()
    await expect(this.page.locator('.bubble.user', { hasText: q })).toBeVisible()
    await expect(this.page.getByRole('region', { name: '回答' }).first()).toBeVisible({
      timeout: ANSWER_TIMEOUT,
    })
  },
)
