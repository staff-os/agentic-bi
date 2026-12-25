import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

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
    await expect(this.page.getByRole('table', { name: '指标' })).toBeVisible()
    await expect(
      this.page
        .getByRole('table', { name: '指标' })
        .getByRole('cell', { name: new RegExp(metric) }),
    ).toHaveCount(0)
  },
)

When('I confirm the card {string}', async function (this: BiWorld, title: string) {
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
  const card = this.page.getByRole('listitem', { name: title }).first()
  await card.getByRole('button', { name: '批准生效' }).click()
})

When('I roll back the card {string}', async function (this: BiWorld, title: string) {
  const card = this.page.getByRole('listitem', { name: title }).first()
  await card.getByRole('button', { name: '回滚' }).click()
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
