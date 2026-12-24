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
Then('repeated Enter during submission sends one pinned question', async function (this: BiWorld) {
  const input = this.page.getByRole('textbox', { name: '问题', exact: true })
  const path = '**/sessions/*/messages'
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let requests = 0
  await this.page.route(path, async (route) => {
    requests++
    await gate
    await route.continue()
  })
  try {
    await input.fill('可以按哪些维度分析？')
    await input.press('Enter')
    await expect.poll(() => requests).toBe(1)
    await input.press('Enter')
    await input.fill('下一条草稿')
    await expect(this.page.locator('.composer .send')).toBeDisabled()
  } finally {
    release()
  }
  await expect(this.page.locator('.assistant.done')).toHaveCount(2)
  await expect(this.page.locator('.bubble.user')).toHaveCount(2)
  await expect(turn(this)).toContainText('限定：交易渠道日汇总')
  await expect(input).toHaveValue('下一条草稿')
  expect(requests).toBe(1)
  await this.page.unroute(path)
})
Then(
  'a delayed discovery stream should show one question and two contract metric buttons',
  async function (this: BiWorld) {
    const page = this.page
    const input = page.getByRole('textbox', { name: '问题', exact: true })
    const text = '有哪些合同'
    const metrics = ['Oracle签约金额', 'Oracle回款金额']
    const dataset = { key: 'contracts', name: 'Oracle 客户合同' }
    await page.route('**/analysis/fields', (route) =>
      route.fulfill({
        json: {
          datasets: [{ ...dataset, domain: '合同' }],
          metrics: metrics.map((name) => ({ name, datasets: [dataset.key] })),
        },
      }),
    )
    await page.reload()
    await page.getByRole('button', { name: '@ 选择数据' }).click()
    await page.getByRole('option', { name: /Oracle 客户合同/ }).click()
    await expect(page.locator('.composer .pinned')).toContainText(dataset.name)
    const events = [
      { type: 'user_message', payload: { text, datasets: [dataset] } },
      { type: 'intent', payload: { intent: 'DISCOVERY' } },
      {
        type: 'dialogue',
        payload: {
          text: '建议先了解' + metrics.join('、') + '。可以点选口径。',
          datasets: [{ ...dataset, selectable: true, dimensions: ['大区'], metrics }],
          prompts: metrics.map((name) => name + '的口径是什么？'),
        },
      },
      { type: 'turn_done', payload: {} },
    ]
    let count = 0
    await page.route('**/sessions/*/messages', async (route) => {
      count++
      await route.fulfill({ status: 202, json: { accepted: true, settlementCards: 0 } })
    })
    let visible = 0
    await page.route('**/sessions/*/events', async (route) => {
      const body = events
        .slice(0, visible)
        .map(
          (event, i) =>
            'data: ' +
            JSON.stringify({ ...event, seq: i + 1, at: new Date().toISOString() }) +
            '\n\n',
        )
        .join('')
      await route.fulfill({ contentType: 'text/event-stream', body })
    })
    await input.fill(text)
    await input.press('Enter')
    await expect(input).toHaveValue('')
    await input.fill(text)
    await input.press('Enter')
    await expect(page.locator('.composer .send')).toBeDisabled()
    await input.clear()
    visible = 1
    await expect(page.locator('.thinking')).toHaveCount(1)
    await expect(page.locator('.steps')).toHaveCount(0)
    visible = events.length
    await expect(page.locator('.assistant.done')).toHaveCount(1)
    await expect(page.locator('.assistant.running')).toHaveCount(0)
    await expect(page.locator('.bubble.user')).toHaveCount(1)
    for (const name of metrics) {
      await expect(reply(this).getByRole('button', { name, exact: true })).toBeEnabled()
    }
    expect(count).toBe(1)
    await page.screenshot({ path: 'cucumber-report/dialogue-contracts.png' })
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
    await expect(card.getByRole('button', { name: metric, exact: true })).toBeVisible()
    const input = this.page.getByRole('textbox', { name: '问题', exact: true })
    await input.fill('保留草稿')
    await card.getByRole('button', { name: metric, exact: true }).click()
    await expect(this.page.locator('.bubble.user').last()).toContainText(metric + '的口径是什么')
    await expect(input).toHaveValue('保留草稿')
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
