import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

Then('the viewer can choose orders but not GMV', async function (this: BiWorld) {
  const card = this.page.getByRole('article', { name: '交易渠道日汇总' })
  await expect(card).toContainText('订单数')
  await expect(card).not.toContainText('GMV')
})
Then('the denial explains permissions without field identifiers', async function (this: BiWorld) {
  const message = this.page.getByRole('alert').filter({ hasText: '权限' }).last()
  await expect(message).toBeVisible()
  await expect(message).not.toContainText(/pay_amount|ds_trade|No access/)
})
