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

function settlement(world: BiWorld, title: string) {
  return world.page.getByRole('listitem', { name: title }).first()
}

When('I check the card {string}', async function (this: BiWorld, title: string) {
  await settlement(this, title).getByRole('button', { name: '检查影响' }).click()
  await expect(settlement(this, title).getByRole('region', { name: '检查结果' })).toBeVisible()
})

When(
  'I confirm the card {string} because {string}',
  async function (this: BiWorld, title: string, reason: string) {
    const card = settlement(this, title)
    await expect(card.getByRole('button', { name: '确认生效' })).toBeDisabled()
    await card.getByLabel('确认理由').fill(reason)
    await card.getByRole('button', { name: '确认生效' }).click()
  },
)

Then(
  'the card {string} should be blocked because {string}',
  async function (this: BiWorld, title: string, reason: string) {
    const card = settlement(this, title)
    await expect(card.getByRole('region', { name: '检查结果' })).toContainText('不能生效')
    await expect(card.getByRole('region', { name: '检查结果' })).toContainText(reason)
    await expect(card.getByRole('button', { name: '确认生效' })).toHaveCount(0)
  },
)

When('I reject the card {string}', async function (this: BiWorld, title: string) {
  await settlement(this, title).getByRole('button', { name: '驳回' }).click()
})

When('I send the card {string} to metric review', async function (this: BiWorld, title: string) {
  await settlement(this, title).getByRole('button', { name: '转入指标评审' }).click()
})

Then(
  'the card {string} should open the caliber {string} of {string}',
  async function (this: BiWorld, title: string, caliber: string, metric: string) {
    await settlement(this, title)
      .getByRole('button', { name: `查看口径 ${caliber}` })
      .click()
    await expect(
      this.page.getByRole('heading', { level: 2 }).filter({ hasText: metric }),
    ).toBeVisible()
  },
)

Then(
  'the card {string} should be {string}',
  async function (this: BiWorld, title: string, status: string) {
    await expect(this.page.getByRole('listitem', { name: title }).first()).toContainText(
      `状态：${status}`,
    )
  },
)

Then('I should be refused access to the steward queue', async function (this: BiWorld) {
  await expect(this.page.getByRole('alert')).toContainText(/steward|管理员/)
})
