import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

Then('the plan should include the step {string}', async function (this: BiWorld, title: string) {
  const plan = this.page.getByRole('region', { name: '分析计划' }).last()
  await expect(plan.locator('li[data-status="DONE"]').filter({ hasText: title })).toHaveCount(1)
})

Then('the plan should not mention {string}', async function (this: BiWorld, text: string) {
  await expect(this.page.getByRole('region', { name: '分析计划' }).last()).not.toContainText(text)
})
