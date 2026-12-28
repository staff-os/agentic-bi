import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

When('I inspect the governance overview', async function (this: BiWorld) {
  const page = this.page
  await page.setViewportSize({ width: 1440, height: 960 })
  const list = page.getByRole('region', { name: '待处理事项' })
  await expect(list.getByRole('button', { name: '评审「退款金额」v2' })).toBeVisible()
  await expect(page.getByRole('region', { name: '自动化状态' })).toContainText('自动选数据集')
  await page.screenshot({ path: 'cucumber-report/steward-home.png' })
  await list.getByRole('button', { name: /^指标变更/ }).click()
  await expect(list.getByRole('button', { name: /^查看沉淀/ })).toHaveCount(0)
})
Then('I can compare the two calibers in the queue', async function (this: BiWorld) {
  const page = this.page
  const panel = page.getByRole('region', { name: /退款金额 v2 待评审/ })
  await expect(panel).toContainText('当前口径 v1')
  await expect(panel).toContainText('待审口径 v2')
  await expect(panel.getByRole('table', { name: '试算对比' })).toBeVisible()
  await page.screenshot({ path: 'cucumber-report/steward-review.png' })
  await useTheme(page, 'dark')
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(panel.getByRole('button', { name: '批准并生效' })).toBeVisible()
  expect(await page.locator('.steward').evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(
    true,
  )
  await page.screenshot({ path: 'cucumber-report/steward-narrow.png' })
  await page.setViewportSize({ width: 1440, height: 960 })
  await page.screenshot({ path: 'cucumber-report/steward-dark.png' })
})
When('I inspect the queued proposal {string}', async function (this: BiWorld, title: string) {
  await this.page.getByRole('button', { name: '审批「' + title + '」' }).click()
  const preview = this.page.getByRole('article', { name: title })
  await expect(preview).toContainText('回放通过')
  await expect(preview.getByRole('button', { name: '批准并发布' })).toBeEnabled()
  await this.page.getByRole('button', { name: '返回总览' }).click()
})

When('I open the governance section {string}', async function (this: BiWorld, name: string) {
  await this.page
    .getByRole('navigation', { name: '治理模块' })
    .getByRole('button', { name, exact: true })
    .click()
})

When('I open the metric details after review', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '查看指标详情', exact: true }).click()
})

Then(
  'I should see the metric {string} in the catalog',
  async function (this: BiWorld, metric: string) {
    await expect(
      this.page
        .getByRole('table', { name: '指标' })
        .getByRole('cell', { name: new RegExp(metric) }),
    ).toBeVisible()
  },
)

Then(
  'I should not see the metric {string} in the catalog',
  async function (this: BiWorld, metric: string) {
    // A paginated first page alone cannot prove that a metric is hidden.
    await expect(this.page.getByRole('table', { name: '指标' })).toBeVisible()
    await this.page.getByLabel('搜索指标').fill(metric)
    await expect(this.page.getByText(/没有符合条件的指标/)).toBeVisible()
    await expect(
      this.page
        .getByRole('table', { name: '指标' })
        .getByRole('cell', { name: new RegExp(metric) }),
    ).toHaveCount(0)
  },
)

When('I confirm the card {string}', async function (this: BiWorld, title: string) {
  await this.page
    .getByRole('button', { name: '查看沉淀「' + title })
    .first()
    .click()
  const card = this.page.getByRole('listitem', { name: title }).first()
  await expect(card).toBeVisible()
  await card.getByRole('button', { name: '确认' }).click()
})

Then(
  'I should not be offered to approve the card {string}',
  async function (this: BiWorld, title: string) {
    const card = this.page.getByRole('listitem', { name: title }).first()
    await expect(card).toContainText('需由另一位数据管理员批准')
    await expect(card.getByRole('button', { name: '批准生效' })).toHaveCount(0)
  },
)

When('I approve the card {string}', async function (this: BiWorld, title: string) {
  await this.page.getByRole('button', { name: /沉淀记录/ }).click()
  await this.page
    .getByRole('button', { name: '查看沉淀「' + title })
    .first()
    .click()
  const card = this.page.getByRole('listitem', { name: title }).first()
  await card.getByRole('button', { name: '批准生效' }).click()
})

When('I roll back the card {string}', async function (this: BiWorld, title: string) {
  const card = this.page.getByRole('listitem', { name: title }).first()
  await card.getByRole('button', { name: '回滚' }).click()
  const dialog = this.page.getByRole('dialog', { name: '回滚口径' })
  await expect(dialog).toContainText(title)
  await dialog.getByRole('button', { name: '确认回滚' }).click()
})

Then(
  'the card {string} should be {string}',
  async function (this: BiWorld, title: string, status: string) {
    await expect(this.page.getByRole('listitem', { name: title }).first()).toContainText(
      `状态：${status}`,
    )
  },
)

Then(
  'the card {string} should say that nothing was compared',
  async function (this: BiWorld, title: string) {
    const card = this.page.getByRole('listitem', { name: title }).first()
    await expect(card).toContainText('回放：没有可比较的结果，该指标没有可用的已验证问句')
    await expect(card).not.toContainText('最大变化')
  },
)

Then('I should be refused access to the steward queue', async function (this: BiWorld) {
  await expect(this.page.getByRole('alert')).toContainText(/steward|管理员/)
})
