import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const card = (world: BiWorld) => world.page.getByRole('region', { name: '需要澄清' }).last()

Then('the clarification says {string}', async function (this: BiWorld, text: string) {
  await expect(card(this)).toContainText(text)
})

Then(
  'the clarification offers {string} but not {string}',
  async function (this: BiWorld, offered: string, missing: string) {
    await expect(card(this).getByRole('button', { name: offered, exact: true })).toBeVisible()
    await expect(card(this).getByRole('button', { name: missing, exact: true })).toHaveCount(0)
    expect(await card(this).evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  },
)

When('I pick the suggested metric {string}', async function (this: BiWorld, metric: string) {
  await card(this).getByRole('button', { name: metric, exact: true }).click()
})

Then('the clarification never mentions {string}', async function (this: BiWorld, hidden: string) {
  await expect(card(this)).toContainText('没有识别到')
  await expect(card(this)).not.toContainText(hidden)
})
