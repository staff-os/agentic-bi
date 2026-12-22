import { Given, When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const turn = (w: BiWorld) => w.page.locator('.turn').last()
const reply = (w: BiWorld) => turn(w).getByRole('region', { name: '对话回复' })

Given('I monitor the dialogue for browser errors', function (this: BiWorld) {
  this.page.on('pageerror', (e) => this.notes.set('dialogueError', e.message))
  this.page.on('console', (e) => {
    if (e.type() === 'error') this.notes.set('dialogueError', e.text())
  })
})
Then('the dialogue should have no browser errors', function (this: BiWorld) {
  expect(this.notes.get('dialogueError')).toBeUndefined()
})
Then(
  'the assistant should reply without querying {string}',
  async function (this: BiWorld, text: string) {
    await expect(reply(this)).toContainText(text, { timeout: 15000 })
    await expect(turn(this).locator('.assistant.done')).toBeVisible()
    await expect(turn(this).locator('.steps-toggle,.clarification,.status')).toHaveCount(0)
    await expect(turn(this).getByRole('region', { name: '回答' })).toHaveCount(0)
  },
)
Then(
  'the latest dialogue should not mention {string}',
  async function (this: BiWorld, text: string) {
    await expect(reply(this)).not.toContainText(text)
  },
)
Then(
  'the discovery cards should fit in the {string} workspace',
  async function (this: BiWorld, theme: string) {
    await this.page.setViewportSize({ width: 1440, height: 960 })
    await expect(
      reply(this).getByRole('button', { name: '使用此数据集 交易渠道日汇总' }),
    ).toBeInViewport()
    expect(await reply(this).evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await this.page.screenshot({ path: 'cucumber-report/dialogue-' + theme + '.png' })
  },
)
When('I pin {string} from the assistant', async function (this: BiWorld, name: string) {
  await reply(this)
    .getByRole('button', { name: '使用此数据集 ' + name })
    .click()
})
When(
  'I inspect {string} in the card for {string}',
  async function (this: BiWorld, metric: string, dataset: string) {
    const card = reply(this).getByRole('listitem').filter({ hasText: dataset })
    await card.getByText('查看指标', { exact: true }).click()
    await card.getByRole('button', { name: metric, exact: true }).click()
    await expect(this.page.locator('.bubble.user').last()).toContainText(metric + '的口径是什么')
  },
)
Then(
  'the same reply should include the definition and data for {string}',
  async function (this: BiWorld, name: string) {
    await expect(reply(this)).toContainText(name + ' · 默认口径')
    await expect(turn(this).getByRole('region', { name: '回答' })).toContainText(name)
    await expect(turn(this).locator('.assistant.done')).toBeVisible()
  },
)
When('I reopen the dialogue titled {string}', async function (this: BiWorld, title: string) {
  await this.page.reload()
  await this.page
    .getByRole('navigation', { name: '会话列表' })
    .getByRole('button', { name: title, exact: true })
    .first()
    .click()
})
Then('the replay should retain the dialogue and its definition', async function (this: BiWorld) {
  const replies = this.page.getByRole('region', { name: '对话回复' })
  await expect(replies).toHaveCount(2)
  await expect(replies.first()).toContainText('剔除测试账号')
  await expect(replies.last()).toContainText('不客气')
})
