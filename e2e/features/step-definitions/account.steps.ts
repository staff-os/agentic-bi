import type { Server } from 'node:http'
import { After, Given, Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import { startIdentityProvider } from '../support/identity-provider.ts'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'
import { openAccountMenu, openTab } from './session.steps.ts'

const OWN_PASSWORD = 'E2e-In-Use-1'
let provider: Server | null = null

After({ tags: '@sso' }, function () {
  provider?.closeAllConnections()
  provider?.close()
  provider = null
})

const main = (w: BiWorld): Locator => w.page.getByRole('navigation', { name: '主导航' })
const row = (w: BiWorld, username: string): Locator =>
  w.page
    .getByRole('table', { name: '内置账号' })
    .getByRole('row')
    .filter({ has: w.page.getByRole('button', { name: `编辑 ${username}`, exact: true }) })

async function signIn(w: BiWorld, user: string, password: string): Promise<void> {
  await w.page.getByLabel('账号').fill(user)
  await w.page.getByLabel('密码', { exact: true }).fill(password)
  await w.page.getByRole('button', { name: '登录', exact: true }).click()
}

async function replacePassword(w: BiWorld, current: string, next: string): Promise<void> {
  const form = w.page.getByRole('form', { name: '修改密码' })
  await form.getByLabel('当前密码').fill(current)
  await form.getByLabel('新密码', { exact: true }).fill(next)
  await form.getByLabel('确认新密码').fill(next)
}

When(
  'I create the account {string} named {string} with the role {string}',
  async function (this: BiWorld, username: string, name: string, role: string) {
    await openTab(this, '账号管理')
    await this.page.getByRole('button', { name: '新增账号' }).click()
    const form = this.page.getByRole('dialog', { name: '新增账号' })
    await form.getByLabel('登录账号').fill(username)
    await form.getByRole('checkbox', { name: '查看者' }).uncheck()
    await form.getByRole('button', { name: '创建账号' }).click()
    await expect(form.getByText('请填写姓名')).toBeVisible()
    await expect(form.getByText('请至少选择一个角色')).toBeVisible()
    await form.getByLabel('姓名').fill(name)
    await form.getByRole('checkbox', { name: role, exact: true }).check()
    await form.getByRole('button', { name: '创建账号' }).click()
    const issued = this.page.getByRole('dialog', { name: '临时密码' })
    this.notes.set('temporary', await issued.locator('code').innerText())
    await issued.getByRole('button', { name: '我已保存' }).click()
    await expect(issued).toHaveCount(0)
  },
)

Then(
  'the account {string} should be {string}',
  async function (this: BiWorld, username: string, state: string) {
    await expect(row(this, username).locator('.badge')).toHaveText(state)
  },
)

When(
  '{string} signs in with the temporary password',
  async function (this: BiWorld, username: string) {
    await this.actor(username)
    await this.page.goto('/')
    await signIn(this, username, this.notes.get('temporary') ?? '')
  },
)

Then('I should have to set a new password', async function (this: BiWorld) {
  await expect(this.page.getByRole('heading', { name: '设置新密码' })).toBeVisible()
  await expect(main(this)).toHaveCount(0)
})

When('I set the new password {string}', async function (this: BiWorld, password: string) {
  await replacePassword(this, this.notes.get('temporary') ?? '', password)
  await this.page.getByRole('button', { name: '保存并继续' }).click()
})

Given(
  'the account {string} named {string} is in use',
  async function (this: BiWorld, username: string, name: string) {
    const { api, token } = await signedIn('ada')
    const draft = { username, displayName: name, email: '', roles: ['analyst'], clearance: 1 }
    const { password } = await send<{ password: string }>(
      api,
      token,
      'post',
      '/api/v1/accounts',
      draft,
    )
    await api.dispose()
    await this.actor(username)
    await this.page.goto('/')
    await signIn(this, username, password)
    await replacePassword(this, password, OWN_PASSWORD)
    await this.page.getByRole('button', { name: '保存并继续' }).click()
    await expect(main(this)).toBeVisible()
  },
)

When(
  'I confirm resetting the password of {string}',
  async function (this: BiWorld, username: string) {
    await openTab(this, '账号管理')
    const trigger = row(this, username).getByRole('button', { name: /^重置密码 / })
    const dialog = this.page.getByRole('dialog', { name: '重置密码' })
    const issued = this.page.getByRole('dialog', { name: '临时密码' })
    await trigger.click()
    await expect(dialog).toContainText(username)
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(trigger).toBeFocused()
    await expect(issued).toHaveCount(0)
    await trigger.click()
    await dialog.getByRole('button', { name: '确认重置' }).click()
    this.notes.set('temporary', await issued.locator('code').innerText())
    await issued.getByRole('button', { name: '我已保存' }).click()
    await expect(issued).toHaveCount(0)
  },
)

When('I disable the account {string}', async function (this: BiWorld, username: string) {
  await openTab(this, '账号管理')
  await row(this, username).getByRole('button', { name: '停用' }).click()
  await this.page
    .getByRole('dialog', { name: '停用账号' })
    .getByRole('button', { name: '确认停用' })
    .click()
})

When('I go back to {string} and open 我的看板', async function (this: BiWorld, username: string) {
  await this.actor(username)
  await this.page.getByRole('button', { name: '我的看板' }).click()
})

Then(
  'I should be told on the sign-in page {string}',
  async function (this: BiWorld, message: string) {
    await expect(this.page.getByText(message)).toBeVisible()
    await expect(this.page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
  },
)

When(
  '{string} signs in elsewhere with a wrong password {int} times',
  async function (this: BiWorld, username: string, times: number) {
    await this.actor(`${username} elsewhere`)
    this.notes.set('username', username)
    await this.page.goto('/')
    for (let i = 0; i < times; i++) {
      const answer = this.page.waitForResponse('**/api/v1/auth/login')
      await signIn(this, username, `wrong-${i}`)
      expect((await answer).status()).toBe(401)
      await expect(this.page.getByRole('alert')).toHaveText('账号或密码错误')
    }
  },
)

Then(
  'signing in with the right password should be refused as {string}',
  async function (this: BiWorld, message: string) {
    await signIn(this, this.notes.get('username') ?? '', OWN_PASSWORD)
    await expect(this.page.getByRole('alert')).toContainText(message)
  },
)

When('I unlock the account {string}', async function (this: BiWorld, username: string) {
  await openTab(this, '账号管理')
  await expect(row(this, username).locator('.badge')).toHaveText('已锁定')
  await row(this, username).getByRole('button', { name: '解锁' }).click()
})

When('I change my password to {string}', async function (this: BiWorld, password: string) {
  const menu = await openAccountMenu(this.page)
  await menu.getByRole('button', { name: '修改密码' }).click()
  await replacePassword(this, OWN_PASSWORD, password)
  const dialog = this.page.getByRole('dialog', { name: '修改密码' })
  await dialog.getByRole('button', { name: '保存新密码' }).click()
  await expect(dialog).toHaveCount(0)
})

When(
  'I sign in as {string} with the password {string}',
  async function (this: BiWorld, username: string, password: string) {
    await signIn(this, username, password)
  },
)

// ------------------------------------------------------------------ single sign-on

Given('the company identity provider is running', async function () {
  provider = await startIdentityProvider()
})

Given(
  'I open the shared address {string} without being signed in',
  async function (this: BiWorld, address: string) {
    await this.actor('visitor')
    await this.page.goto(address)
  },
)

When('I sign in with the company account and cancel there', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '使用企业账号登录' }).click()
  await this.page.getByRole('button', { name: '拒绝' }).click()
})

When(
  'I sign in with the company account as {string} named {string}',
  async function (this: BiWorld, user: string, name: string) {
    await this.page.getByRole('button', { name: '使用企业账号登录' }).click()
    await this.page.getByLabel('工号').fill(user)
    await this.page.getByLabel('姓名').fill(name)
    await this.page.getByRole('button', { name: '同意' }).click()
    await expect(this.page.locator('.account-menu .user')).toHaveText(name)
  },
)

Then('the address should be {string}', async function (this: BiWorld, address: string) {
  await expect(this.page).toHaveURL(address)
})

Then('I should not be offered to change my password', async function (this: BiWorld) {
  const menu = await openAccountMenu(this.page)
  await expect(menu.getByRole('button', { name: '退出登录' })).toBeVisible()
  await expect(menu.getByRole('button', { name: '修改密码' })).toHaveCount(0)
})
