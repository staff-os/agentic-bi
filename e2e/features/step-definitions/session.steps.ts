import { Given, Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

Given('I am not signed in', async function (this: BiWorld) {
  await this.actor('anonymous')
  await this.page.goto('/')
})

Given('I am signed in as {string}', async function (this: BiWorld, user: string) {
  // Coming back to an actor from earlier in the scenario: still signed in, start from home.
  const returning = this.actors.has(user)
  await this.actor(user)
  await this.page.goto('/')
  if (!returning) await this.page.getByRole('button', { name: new RegExp(`（${user}）`) }).click()
  await expect(this.page.getByRole('navigation', { name: '主导航' })).toBeVisible()
})

When('I open the {string} tab', async function (this: BiWorld, tab: string) {
  await this.page
    .getByRole('navigation', { name: '主导航' })
    .getByRole('button', { name: tab })
    .click()
  await expect(
    this.page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: tab }),
  ).toHaveAttribute('aria-current', 'page')
})

Then('I should see the demo users to sign in with', async function (this: BiWorld) {
  await expect(this.page.getByRole('heading', { name: '智析 BI' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: /（alice）/ })).toBeVisible()
})

When('I sign out', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '退出' }).click()
})

When('I reload the page', async function (this: BiWorld) {
  await this.page.reload()
})

Then('I should still be signed in', async function (this: BiWorld) {
  await expect(this.page.getByRole('navigation', { name: '主导航' })).toBeVisible()
})
