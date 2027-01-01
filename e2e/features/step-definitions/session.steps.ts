import { Given, Then, When } from '@cucumber/cucumber'
import { expect, type Locator, type Page } from '@playwright/test'
import * as pages from '../../verify/pages.ts'
import { onPhone, showSidebar, sidebarDrawer } from '../../verify/pages.ts'
import type { BiWorld } from '../support/world.ts'

export { E2E_PASSWORD } from '../../verify/pages.ts'

/** Opens the account menu at the foot of the side bar and returns it. */
export async function openAccountMenu(page: Page): Promise<Locator> {
  await showSidebar(page)
  await page.getByRole('button', { name: /^账户：/ }).click()
  const menu = page.getByRole('group', { name: '账户', exact: true })
  await expect(menu).toBeVisible()
  return menu
}

/** Picks the appearance in the account menu and leaves the page as it was. */
export async function useTheme(page: Page, theme: string): Promise<void> {
  const menu = await openAccountMenu(page)
  const name = theme === 'blue-nssa' ? '企业蓝' : theme === 'dark' ? '深色' : '浅色'
  const choice = menu.getByRole('button', { name, exact: true })
  await choice.click()
  await expect(choice).toHaveAttribute('aria-pressed', 'true')
  await page.keyboard.press('Escape')
  await expect(menu).toHaveCount(0)
  if (onPhone(page)) {
    await page.keyboard.press('Escape')
    await expect(sidebarDrawer(page)).toBeHidden()
  }
}

/** The sidebar navigation of the 企业 space. */
export const orgNav = (w: BiWorld): Locator => pages.orgNav(w.page)

export const openTab = (w: BiWorld, tab: string): Promise<void> => pages.openTab(w.page, tab)

Given('I am not signed in', async function (this: BiWorld) {
  await this.actor('anonymous')
  await this.page.goto('/')
})

export const signInWithPassword = (w: BiWorld, user: string): Promise<void> =>
  pages.signIn(w.page, user)

Given('I am signed in as {string}', async function (this: BiWorld, user: string) {
  // Coming back to an actor from earlier in the scenario: still signed in, start from home.
  const returning = this.actors.has(user)
  await this.actor(user)
  await this.page.goto('/')
  if (!returning) {
    await signInWithPassword(this, user)
  }
  await expect(pages.mainNav(this.page)).toBeVisible()
})

When('I open the {string} tab', async function (this: BiWorld, tab: string) {
  await openTab(this, tab)
})

Then('I should see the demo users to sign in with', async function (this: BiWorld) {
  await expect(this.page.getByRole('heading', { name: '智析 BI' })).toBeVisible()
  await expect(this.page.getByLabel('账号')).toBeVisible()
  await expect(this.page.getByLabel('密码', { exact: true })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
})

When('I sign out', async function (this: BiWorld) {
  const menu = await openAccountMenu(this.page)
  await menu.getByRole('button', { name: '退出登录' }).click()
})

When('I reload the page', async function (this: BiWorld) {
  await this.page.reload()
})

Then('I should still be signed in', async function (this: BiWorld) {
  await expect(pages.mainNav(this.page)).toBeVisible()
})
