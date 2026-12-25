import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signInWithPassword } from './session.steps.ts'
import { openBoardMenu } from './dashboard.steps.ts'

const DATA_TIMEOUT = 20_000

const widget = (w: BiWorld, title: string) =>
  w.page.getByRole('region', { name: title, exact: true })

When('I choose {string}', async function (this: BiWorld, label: string) {
  await this.page.getByRole('button', { name: label, exact: true }).click()
})

When(
  'I let the widget {string} open the dashboard {string}',
  async function (this: BiWorld, title: string, target: string) {
    await this.page
      .getByRole('group', { name: `${title}的布局` })
      .getByRole('button', { name: '编辑', exact: true })
      .click()
    const dialog = this.page.getByRole('dialog', { name: '编辑组件' })
    const field = dialog.getByLabel('点击后可打开的看板')
    await field.selectOption({ label: target }, { timeout: DATA_TIMEOUT })
    await expect(dialog.getByText('打开时会带上当前的时间、筛选和点击的取值。')).toBeVisible()
    await dialog.locator('button[type=submit]').click()
    await expect(dialog).toBeHidden()
  },
)

Then('the jump should say {string}', async function (this: BiWorld, text: string) {
  await expect(this.page.getByRole('status').filter({ hasText: text })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

Then('the dashboard should say {string}', async function (this: BiWorld, text: string) {
  await expect(this.page.locator('.db-status')).toContainText(text, { timeout: DATA_TIMEOUT })
})

When('I set the automatic refresh to {string}', async function (this: BiWorld, label: string) {
  await this.page.getByLabel('自动刷新').selectOption({ label })
})

When('I present the dashboard full screen', async function (this: BiWorld) {
  const menu = await openBoardMenu(this, '更多看板操作')
  await menu.getByRole('menuitem', { name: '全屏', exact: true }).click()
})

Then('the dashboard should be presented full screen', async function (this: BiWorld) {
  await expect(this.page.locator('.dashboard-page.presenting')).toBeVisible()
  await expect(this.page.getByRole('button', { name: '退出全屏' })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await expect(this.page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
  await expect(this.page.getByRole('button', { name: '← 看板' })).toHaveCount(0)
})

When('I press {string}', async function (this: BiWorld, key: string) {
  await this.page.keyboard.press(key)
})

Then('the dashboard should not be presented full screen', async function (this: BiWorld) {
  await expect(this.page.locator('.dashboard-page.presenting')).toHaveCount(0)
  await expect(this.page.getByRole('button', { name: '更多看板操作' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '编辑', exact: true })).toBeVisible()
})

Then(
  'the widget {string} should show the drill path {string}',
  async function (this: BiWorld, title: string, path: string) {
    const nav = widget(this, title).getByRole('navigation', { name: '下钻路径' })
    const parts = path.split(/\s*›\s*/).filter(Boolean)
    const pattern = new RegExp(
      parts.map((p) => p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('\\s*›?\\s*'),
    )
    await expect(nav).toContainText(pattern)
    const current = parts.at(-1)
    if (current) {
      await expect(nav.locator('[aria-current="location"]')).toHaveText(current)
    }
  },
)

When(
  'I go back to {string} in the widget {string}',
  async function (this: BiWorld, label: string, title: string) {
    await widget(this, title)
      .getByRole('navigation', { name: '下钻路径' })
      .getByRole('button', { name: label })
      .click()
    await expect(widget(this, title).getByRole('navigation', { name: '下钻路径' })).toHaveCount(0)
  },
)

When('I export the dashboard to Excel', async function (this: BiWorld) {
  const menu = await openBoardMenu(this, '分享')
  const download = this.page.waitForEvent('download')
  await menu.getByRole('menuitem', { name: '导出 Excel' }).click()
  this.notes.set('download', (await download).suggestedFilename())
  await expect(this.page.getByRole('status').filter({ hasText: '已导出' })).toBeVisible()
})

Then(
  'a file named like {string} should be downloaded',
  async function (this: BiWorld, pattern: string) {
    const name = this.notes.get('download') ?? ''
    const regex = new RegExp(
      '^' +
        pattern
          .split('*')
          .map((p) => p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
          .join('.*') +
        '$',
    )
    expect(name).toMatch(regex)
  },
)

When('I copy the dashboard link', async function (this: BiWorld) {
  const menu = await openBoardMenu(this, '分享')
  await menu.getByRole('menuitem', { name: '复制链接' }).click()
  await expect(this.page.getByText(/已复制链接|请手动复制/)).toBeVisible()
  // The address follows the view, so it is the link that was copied.
  await expect(this.page).toHaveURL(/[?&]view=/)
  this.notes.set('link', this.page.url())
})

When('{string} opens the copied link', async function (this: BiWorld, user: string) {
  const link = this.notes.get('link')
  if (!link) throw new Error('No link was copied')
  const returning = this.actors.has(user)
  await this.actor(user)
  await this.page.goto(link)
  if (!returning) {
    await signInWithPassword(this, user)
  }
})

Then('the dashboard {string} should be open', async function (this: BiWorld, title: string) {
  await expect(this.page.getByRole('heading', { level: 2, name: title })).toBeVisible()
})

Then(
  'the dashboard filter {string} should show {string}',
  async function (this: BiWorld, dimension: string, value: string) {
    await expect(
      this.page.getByRole('group', { name: '看板筛选' }).locator('summary', { hasText: dimension }),
    ).toContainText(value)
  },
)
