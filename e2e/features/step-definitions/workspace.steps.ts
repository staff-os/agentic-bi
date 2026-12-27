import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const ANSWER_TIMEOUT = 30_000

const box = (w: BiWorld): Locator => w.page.getByRole('textbox', { name: '问题', exact: true })
const lastReply = (w: BiWorld): Locator =>
  w.page.getByRole('article', { name: '智析助手的回复' }).last()
const lastAnswer = (w: BiWorld): Locator => w.page.getByRole('region', { name: '回答' }).last()
const history = (w: BiWorld): Locator => w.page.getByRole('navigation', { name: '会话列表' })
const head = (w: BiWorld): Locator => w.page.locator('.conversation-head')

/** Opens the menu of the conversation shown on the page. */
async function openMenu(w: BiWorld): Promise<Locator> {
  await head(w)
    .getByRole('button', { name: /^会话「.*」的操作$/ })
    .click()
  return head(w).getByRole('group', { name: /^会话「.*」的操作$/ })
}

Then(
  'I should be greeted as {string} with a question box',
  async function (this: BiWorld, name: string) {
    await expect(this.page.getByRole('heading', { level: 2, name: /^你好/ })).toContainText(
      `你好，${name}`,
    )
    await expect(box(this)).toBeVisible()
  },
)

When(
  'I type {string} and a line break in the question box',
  async function (this: BiWorld, question: string) {
    await box(this).fill(question)
    await box(this).press('Shift+Enter')
    await expect(box(this)).toHaveValue(`${question}\n`)
  },
)

When('I send the question with Enter', async function (this: BiWorld) {
  const question = (await box(this).inputValue()).trim()
  await box(this).press('Enter')
  await expect(this.page.locator('.bubble.user', { hasText: question }).last()).toBeVisible()
})

Then('the reply should be {string}', async function (this: BiWorld, status: string) {
  await expect(lastReply(this).getByText(status, { exact: true })).toBeVisible({
    timeout: ANSWER_TIMEOUT,
  })
})

Then(
  'the reply should name its data source {string}',
  async function (this: BiWorld, name: string) {
    await expect(lastAnswer(this)).toContainText(`数据来源：${name}`)
  },
)

When('I switch the answer to {string}', async function (this: BiWorld, view: string) {
  await lastAnswer(this)
    .getByRole('group', { name: '展示方式' })
    .getByRole('button', { name: view, exact: true })
    .click()
})

When('I pick the data {string} with @', async function (this: BiWorld, name: string) {
  await box(this).fill(`@${name.slice(0, 2)}`)
  await this.page.getByRole('listbox', { name: '选择数据' }).getByRole('option', { name }).click()
  await expect(this.page.getByRole('list', { name: '限定的数据' })).toContainText(name)
  await expect(box(this)).toHaveValue('')
})

When('I open the data picker', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '@ 选择数据' }).click()
  await expect(this.page.getByRole('listbox', { name: '选择数据' })).toBeVisible()
})

Then(
  'my question should note it was limited to {string}',
  async function (this: BiWorld, name: string) {
    await expect(this.page.locator('.user-message').last()).toContainText(`限定：${name}`)
  },
)

Then(
  'I should be told the chosen data has no {string}',
  async function (this: BiWorld, metric: string) {
    await expect(this.page.getByRole('region', { name: '不在所选数据中' }).last()).toContainText(
      `没有「${metric}」`,
      { timeout: ANSWER_TIMEOUT },
    )
  },
)

When('I ask again without the limit', async function (this: BiWorld) {
  await this.page
    .getByRole('region', { name: '不在所选数据中' })
    .last()
    .getByRole('button', { name: '取消限定后重问' })
    .click()
  await expect(this.page.getByRole('list', { name: '限定的数据' })).toHaveCount(0)
})

When('I pin the open conversation', async function (this: BiWorld) {
  await (await openMenu(this)).getByRole('button', { name: '置顶' }).click()
})

Then(
  'the first conversation in the history should be pinned and called {string}',
  async function (this: BiWorld, title: string) {
    const first = history(this).getByRole('listitem').first()
    await expect(first).toContainText(title)
    await expect(first.getByLabel('已置顶')).toBeVisible()
  },
)

When('I rename the open conversation to {string}', async function (this: BiWorld, title: string) {
  const menu = await openMenu(this)
  await menu.getByRole('button', { name: '重命名' }).click()
  await menu.getByLabel('新标题').fill(title)
  await menu.getByRole('button', { name: '保存' }).click()
  await expect(head(this).getByRole('heading', { level: 2 })).toHaveText(title)
})

Then('the history should list {string}', async function (this: BiWorld, title: string) {
  await expect(history(this).locator('button.session', { hasText: title })).toBeVisible()
})

When('I delete the open conversation', async function (this: BiWorld) {
  const menu = await openMenu(this)
  await menu.getByRole('button', { name: '删除' }).click()
  const dialog = this.page.getByRole('dialog', { name: '删除会话' })
  await expect(dialog).toContainText('不可恢复')
  await this.page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(head(this).getByRole('button', { name: /^会话「.*」的操作$/ })).toBeFocused()
  await (await openMenu(this)).getByRole('button', { name: '删除' }).click()
  await dialog.getByRole('button', { name: '确认删除' }).click()
})

Then('the history should not list {string}', async function (this: BiWorld, title: string) {
  await expect(history(this).locator('button.session', { hasText: title })).toHaveCount(0)
})

When('I choose to ask about {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('article', { name }).getByRole('button', { name: '去提问' }).click()
})

Then(
  'the question box should be limited to {string}',
  async function (this: BiWorld, name: string) {
    await expect(this.page.getByRole('list', { name: '限定的数据' })).toContainText(name)
    await expect(box(this)).toBeVisible()
  },
)
