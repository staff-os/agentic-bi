import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const ANSWER_TIMEOUT = 30_000

// 追问气泡先于回答出现。相邻两轮可能有同名列，检查和操作均需等待本轮回答。
export const latestAnswer = (w: BiWorld) =>
  w.page.locator('.turn').last().getByRole('region', { name: '回答' }).last()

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
    const answer = latestAnswer(this)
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

Then('I should see an analysis plan running automatically', async function (this: BiWorld) {
  const plan = this.page.getByRole('region', { name: '分析计划' }).last()
  await expect(plan).toBeVisible({ timeout: ANSWER_TIMEOUT })
  await expect(plan.getByRole('button', { name: '确认并执行' })).toHaveCount(0)
  await expect(plan.getByRole('progressbar', { name: '分析进度' })).toBeVisible()
  await expect(plan.locator('li[data-status="DONE"]').first()).toBeVisible({
    timeout: ANSWER_TIMEOUT,
  })
})

When('I adjust the plan to break down only by channel', async function (this: BiWorld) {
  const page = this.page
  const plan = page.getByRole('region', { name: '分析计划' }).last()
  await plan.getByRole('button', { name: '调整计划' }).click()
  const dialog = page.getByRole('dialog', { name: '调整分析计划' })
  await expect(dialog.getByRole('checkbox', { name: '渠道' })).toBeChecked()
  const province = dialog.getByRole('checkbox', { name: '省份' })
  await expect(province).toBeChecked()
  await province.uncheck()
  await expect(dialog).toContainText('已选 1 / 5')
  await dialog.getByRole('button', { name: '应用并重新分析' }).click()
  await expect(dialog).toHaveCount(0)
})

When('I rerun the latest attribution', async function (this: BiWorld) {
  await this.page
    .getByRole('region', { name: '分析计划' })
    .last()
    .getByRole('button', { name: '重新分析', exact: true })
    .click()
})

Then(
  'I should see {int} independent attribution reports',
  async function (this: BiWorld, count: number) {
    const plans = this.page.getByRole('region', { name: '分析计划' })
    await expect(plans).toHaveCount(count, { timeout: ANSWER_TIMEOUT })
    await expect(this.page.getByRole('region', { name: '分析报告' })).toHaveCount(count, {
      timeout: ANSWER_TIMEOUT,
    })
    await expect(this.page.getByRole('region', { name: '审查结论' })).toHaveCount(count)
    // 省份和渠道两个维度，再加一步逐层定位；只选渠道时没有可以继续拆的维度。
    await expect(plans.first().locator('li[data-status="DONE"]')).toHaveCount(6)
    await expect(plans.first()).toContainText('逐层定位')
    await expect(plans.first()).toContainText('按 省份 拆解')
    for (let i = 1; i < count; i++) {
      const plan = plans.nth(i)
      await expect(plan.locator('li[data-status="DONE"]')).toHaveCount(4)
      await expect(plan).toContainText('按 渠道 拆解')
      await expect(plan).not.toContainText('按 省份 拆解')
      await expect(plan.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '4')
      await expect(plan.getByRole('button', { name: '重新分析', exact: true })).toBeEnabled()
    }
  },
)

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
