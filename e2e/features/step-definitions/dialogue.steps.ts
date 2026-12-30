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
Then(
  'the definition card should fit in the {string} conversation',
  async function (this: BiWorld, theme: string) {
    const card = reply(this).locator('.bi-definition')
    await expect(card).toContainText('GMV')
    await expect(card).toContainText('剔除测试账号')
    await expect(card).toContainText('交易渠道日汇总')
    await expect(card).toContainText('渠道')
    await card.scrollIntoViewIfNeeded()
    expect(await card.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await this.page.screenshot({ path: 'cucumber-report/definition-' + theme + '.png' })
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
  'a {int} rejection should keep the pinned draft until I resend it',
  async function (this: BiWorld, status: number) {
    const page = this.page
    const input = page.getByRole('textbox', { name: '问题', exact: true })
    const send = page.getByRole('button', { name: '发送', exact: true })
    const question = '上周按渠道统计订单数'
    const reason =
      status === 429 ? '提问过于频繁，请 1 秒后再试' : '当前会话还在处理上一条请求，请稍后再试。'
    const requests: { text: string; datasets: string[] }[] = []
    const path = '**/sessions/*/messages'
    await page.route(path, async (route) => {
      requests.push(route.request().postDataJSON())
      if (requests.length === 1) {
        await route.fulfill({
          status,
          headers: status === 429 ? { 'Retry-After': '1' } : {},
          json: { code: status === 429 ? 'RATE_LIMITED' : 'CONFLICT', message: reason },
        })
      } else {
        await route.continue()
      }
    })
    try {
      await input.fill(question)
      await send.click()
      await expect(page.getByText(reason, { exact: true })).toBeVisible()
      await expect(input).toHaveValue(question)
      await expect(page.locator('.bubble.user')).toHaveCount(1)
      await expect(send).toBeEnabled()
      expect(requests).toHaveLength(1)
      expect(requests[0]?.datasets).toHaveLength(1)
      await send.click()
      await expect(page.locator('.bubble.user')).toHaveCount(2)
      await expect(turn(this)).toContainText('限定：交易渠道日汇总')
      await expect(turn(this).getByRole('region', { name: '回答' })).toBeVisible({ timeout: 30000 })
      await expect(input).toHaveValue('')
      await expect(page.getByText(reason, { exact: true })).toHaveCount(0)
      expect(requests).toHaveLength(2)
      expect(requests[1]).toMatchObject({ text: question, datasets: requests[0]?.datasets })
    } finally {
      await page.unroute(path)
    }
  },
)

Then(
  'a throttled event stream should recover one answer without resubmitting',
  async function (this: BiWorld) {
    const page = this.page
    let sends = 0
    page.on('request', (req) => {
      if (req.method() === 'POST' && req.url().endsWith('/messages')) sends++
    })
    await page.route(
      '**/sessions/*/events',
      (route) =>
        route.fulfill({
          status: 429,
          headers: { 'Retry-After': '2' },
          json: { code: 'RATE_LIMITED' },
        }),
      { times: 1 },
    )
    await page.getByRole('textbox', { name: '问题', exact: true }).fill('上周GMV')
    const send = page.getByRole('button', { name: '发送', exact: true })
    await send.click()
    const waiting = page.getByText(/正在等待自动重连/)
    await expect(waiting).toBeVisible()
    await expect(send).toBeDisabled()
    await expect(turn(this).getByRole('region', { name: '回答' })).toBeVisible({ timeout: 30000 })
    await expect(waiting).toHaveCount(0)
    await expect(page.locator('.bubble.user')).toHaveCount(1)
    expect(sends).toBe(1)
  },
)

Then(
  'I can search a long discovery reply and change its selection without submitting',
  async function (this: BiWorld) {
    const page = this.page
    const cards = ['合同', '订单', '库存', '回款', '关联数据', '客户'].map((name, i) => ({
      key: 'sample' + i,
      name,
      selectable: i !== 4,
      dimensions: ['大区'],
      metrics: i === 5 ? ['人数', '等级', '收入', '成本', 'VIP客户数'] : [name + '数'],
    }))
    await page.route('**/analysis/fields', (route) =>
      route.fulfill({
        json: {
          datasets: cards.map(({ key, name }) => ({ key, name, domain: '测试' })),
          metrics: cards.flatMap((d) => d.metrics.map((name) => ({ name, datasets: [d.key] }))),
        },
      }),
    )
    await page.reload()
    const text = '有哪些数据'
    const events = [
      { type: 'user_message', payload: { text } },
      { type: 'dialogue', payload: { text: '请选择数据集。', datasets: cards } },
      { type: 'turn_done', payload: {} },
    ]
    let count = 0
    await page.route('**/sessions/*/messages', (route) => {
      count++
      return route.fulfill({ status: 202, json: { accepted: true, settlementCards: 0 } })
    })
    await page.route('**/sessions/*/events', (route) =>
      route.fulfill({
        contentType: 'text/event-stream',
        body: events
          .map(
            (e, i) =>
              'data: ' +
              JSON.stringify({ ...e, seq: i + 1, at: new Date().toISOString() }) +
              '\n\n',
          )
          .join(''),
      }),
    )
    const input = page.getByRole('textbox', { name: '问题', exact: true })
    await input.fill(text)
    await input.press('Enter')
    const list = reply(this)
    const search = list.getByRole('searchbox')
    const choice = (name: string) =>
      list.getByRole('button', { name: '使用此数据集 ' + name, exact: true })
    const cancel = (name: string) =>
      list.getByRole('button', { name: '已选择 ' + name + '，取消选择', exact: true })
    await expect(list.getByRole('listitem')).toHaveCount(5)
    await expect(list.getByRole('checkbox')).toHaveCount(0)
    await input.fill('保留这份草稿')
    await search.fill('vip')
    await expect(list.getByRole('button', { name: 'VIP客户数', exact: true })).toBeVisible()
    await choice('客户').click()
    await expect(input).toBeFocused()
    await expect(page.locator('.composer .pinned')).toContainText('客户')
    await search.fill('无匹配数据')
    await expect(list).toContainText('本轮没有匹配')
    await search.clear()
    await list.getByRole('button', { name: '查看全部 6 个数据集' }).click()
    await expect(cancel('客户')).toBeEnabled()
    await expect(choice('关联数据')).toHaveCount(0)
    await choice('合同').click()
    await choice('订单').click()
    await expect(choice('库存')).toBeDisabled()
    await expect(list).toContainText('已选 3 / 3')
    await list.screenshot({ path: 'cucumber-report/dataset-limit.png' })
    await expect(list.getByRole('button', { name: '库存数', exact: true })).toBeEnabled()
    await cancel('订单').click()
    await expect(choice('库存')).toBeEnabled()
    await page.getByRole('button', { name: '取消限定「合同」' }).click()
    await expect(choice('合同')).toBeEnabled()
    await search.fill('客户')
    await expect(list.getByText('维度 · 大区')).toBeVisible()
    const extra = list.getByRole('button', { name: 'VIP客户数', exact: true })
    await expect(extra).toBeHidden()
    await list.locator('summary').press('Enter')
    await expect(extra).toBeVisible()
    await list.locator('summary').press('Enter')
    await expect(extra).toBeHidden()
    await expect(list.getByText('维度 · 大区')).toBeVisible()
    await list.screenshot({ path: 'cucumber-report/dataset-search.png' })
    await cancel('客户').click()
    await expect(page.locator('.composer .pinned')).toHaveCount(0)
    await expect(input).toHaveValue('保留这份草稿')
    expect(count).toBe(1)
  },
)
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
  await expect(
    reply(this).getByRole('button', { name: '已选择 ' + name + '，取消选择' }),
  ).toBeEnabled()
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
  await expect(replies.last()).toContainText('智析助手')
})
