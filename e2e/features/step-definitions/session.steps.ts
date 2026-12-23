import { Given, Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

/** Pages of the personal space, by the names the features use. */
const MINE: Record<string, string> = {
  问数: '新建任务',
  看板: '我的看板',
  分析: '我的分析',
  订阅与告警: '我的订阅',
  我的数据: '我的数据',
}

/** The sidebar navigation of the 企业 space. */
export const orgNav = (w: BiWorld): Locator => w.page.getByRole('navigation', { name: '企业导航' })

/**
 * Opens a page: one of the personal space's side bar entries, or one of the 企业 space's side bar
 * entries (switching to it first).
 */
export async function openTab(w: BiWorld, tab: string): Promise<void> {
  const mine = MINE[tab]
  const space = w.page.getByRole('navigation', { name: '主导航' })
  if (mine) {
    await space.getByRole('button', { name: '我的', exact: true }).click()
    const scope =
      mine === '新建任务'
        ? w.page.getByRole('complementary', { name: '我的' })
        : w.page.getByRole('navigation', { name: '我的导航' })
    const entry = scope.getByRole('button', { name: mine })
    await entry.click()
    await expect(entry).toHaveAttribute('aria-current', 'page')
    return
  }
  await space.getByRole('button', { name: '企业', exact: true }).click()
  const entry = orgNav(w).getByRole('button', { name: tab, exact: true })
  await entry.click()
  await expect(entry).toHaveAttribute('aria-current', 'page')
}

Given('I am not signed in', async function (this: BiWorld) {
  await this.actor('anonymous')
  await this.page.goto('/')
})

export const E2E_PASSWORD = process.env.BI_AUTH_BOOTSTRAP_PASSWORD ?? 'Admin@123456'

export async function signInWithPassword(w: BiWorld, user: string): Promise<void> {
  await w.page.getByLabel('账号').fill(user)
  await w.page.getByLabel('密码', { exact: true }).fill(E2E_PASSWORD)
  await w.page.getByRole('button', { name: '登录', exact: true }).click()
}

Given('I am signed in as {string}', async function (this: BiWorld, user: string) {
  // Coming back to an actor from earlier in the scenario: still signed in, start from home.
  const returning = this.actors.has(user)
  await this.actor(user)
  await this.page.goto('/')
  if (!returning) {
    await signInWithPassword(this, user)
  }
  await expect(this.page.getByRole('navigation', { name: '主导航' })).toBeVisible()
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
  await this.page.getByRole('button', { name: '退出' }).click()
})

When('I reload the page', async function (this: BiWorld) {
  await this.page.reload()
})

Then('I should still be signed in', async function (this: BiWorld) {
  await expect(this.page.getByRole('navigation', { name: '主导航' })).toBeVisible()
})
