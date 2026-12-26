import { Given, Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'
import { send, signedIn, openBoardMenu } from './dashboard.steps.ts'

const DATA_TIMEOUT = 20_000

const message = (w: BiWorld, title: string): Locator =>
  w.page.getByRole('article', { name: title }).first()

const inboxButton = (w: BiWorld): Locator => w.page.getByRole('button', { name: /^消息/ })

// ------------------------------------------------------------------ setup through the API

Given(
  '{string} has run an order count alert {string} for {string}',
  async function (this: BiWorld, owner: string, name: string, recipient: string) {
    const { api, token } = await signedIn(owner)
    try {
      const item = await send<{ id: string }>(api, token, 'post', '/api/v1/monitor/alerts', {
        name,
        spec: {
          type: 'alert',
          metric: 'order_cnt',
          grain: 'week',
          condition: { kind: 'threshold', op: '>', value: 0 },
          time: '09:00',
          recipients: [owner, recipient],
          channels: ['inbox'],
        },
      })
      const run = await send<{ status: string }>(
        api,
        token,
        'post',
        `/api/v1/monitor/items/${item.id}/run`,
      )
      expect(run.status).toBe('TRIGGERED')
    } finally {
      await api.dispose()
    }
  },
)

// ------------------------------------------------------------------ subscriptions

When(
  'I subscribe to the dashboard as {string} for {string}',
  async function (this: BiWorld, name: string, recipient: string) {
    const menu = await openBoardMenu(this, '分享')
    await menu.getByRole('menuitem', { name: '订阅', exact: true }).click()
    const dialog = this.page.getByRole('dialog', { name: '订阅看板' })
    await dialog.getByLabel('名称').fill(name)
    await dialog.getByLabel('添加收件人').selectOption(recipient)
    await expect(dialog.getByRole('listitem').filter({ hasText: `（${recipient}）` })).toBeVisible()
    await dialog.getByRole('button', { name: '保存订阅' }).click()
    await expect(dialog).toBeHidden()
  },
)

When('I open the list {string}', async function (this: BiWorld, list: string) {
  await this.page.getByRole('tab', { name: new RegExp(`^${list}`) }).click()
})

async function runNow(this: BiWorld, name: string) {
  const table = this.page.getByRole('table', { name: /^(订阅|告警)$/ })
  const row = table.getByRole('row').filter({ hasText: name })
  await expect(row).toHaveCount(1)
  // The actions sit on the row right after the item's own row.
  const actions = row.locator('xpath=following-sibling::tr[1]')
  await actions.getByRole('button', { name: /^立即(检查|发送)$/ }).click()
}

When('I run {string} now', runNow)

function gate() {
  let release: () => void = () => undefined
  const promise = new Promise<void>((resolve) => {
    release = resolve
  })
  return { promise, release }
}

When(
  'I open messages during {string} with the old list arriving {string}',
  async function (this: BiWorld, name: string, order: string) {
    const { page } = this
    const run = gate()
    const oldList = gate()
    const captured = gate()
    let pendingList: Promise<void> | undefined
    // 暂缓真实请求，确保首次读取消息时告警尚未执行。两种顺序均不伪造接口数据。
    await page.route(
      '**/api/v1/monitor/items/*/run',
      async (route) => {
        await run.promise
        await route.continue()
      },
      { times: 1 },
    )
    try {
      await runNow.call(this, name)
      const initial = page.waitForResponse((r) =>
        new URL(r.url()).pathname.endsWith('/api/v1/inbox'),
      )
      await inboxButton(this).click()
      expect(await (await initial).text()).not.toContain(name)
      const filter = page.getByLabel('消息类型')
      if (order === 'last') {
        // 保持拦截器有效，避免运行请求结束时浏览器自动放行尚未返回的旧列表。
        await page.route('**/api/v1/inbox?kind=ALERT', async (route) => {
          if (pendingList) return route.continue()
          const response = await route.fetch()
          pendingList = oldList.promise.then(() => route.fulfill({ response }))
          captured.release()
          await pendingList
        })
        await filter.selectOption('ALERT')
        await captured.promise
      }
      const finished = page.waitForResponse('**/api/v1/monitor/items/*/run')
      run.release()
      expect((await finished).ok()).toBe(true)
      const notice = page.getByRole('article', { name: new RegExp('^【告警】' + name) })
      await expect(notice).toHaveCount(1)
      await expect(inboxButton(this)).toHaveAccessibleName(/条未读/)
      if (order === 'last') {
        const delayed = page.waitForResponse('**/api/v1/inbox?kind=ALERT')
        oldList.release()
        await (await delayed).finished()
        await expect(filter).toHaveValue('ALERT')
        await expect(notice).toHaveCount(1)
      }
    } finally {
      run.release()
      oldList.release()
      await pendingList
    }
  },
)

Then('I should be told {string}', async function (this: BiWorld, text: string) {
  await expect(this.page.getByRole('status').filter({ hasText: text })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

// ------------------------------------------------------------------ alerts

When(
  'I start a new alert {string} on {string} split by {string} when it drops more than {string} percent',
  async function (this: BiWorld, name: string, metric: string, split: string, percent: string) {
    await this.page.getByRole('button', { name: '新建告警' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建告警' })
    await dialog.getByLabel('名称').fill(name)
    await dialog.getByLabel('指标').selectOption({ label: metric })
    await dialog.getByLabel('拆分维度').selectOption({ label: split })
    await dialog.getByLabel('变化幅度').fill(percent)
  },
)

When('I ask the alert to analyze what it finds', async function (this: BiWorld) {
  await this.page.getByRole('dialog').getByLabel('触发后自动分析原因').check()
})

When('I try the alert', async function (this: BiWorld) {
  await this.page.getByRole('dialog').getByRole('button', { name: '试运行' }).click()
})

Then('the trial should fire for {string}', async function (this: BiWorld, member: string) {
  const result = this.page.getByRole('dialog').getByRole('table', { name: '试运行结果' })
  await expect(result).toBeVisible({ timeout: DATA_TIMEOUT })
  await expect(result.getByRole('row').filter({ hasText: member })).toContainText('会触发')
})

Then('the trial should not fire for {string}', async function (this: BiWorld, member: string) {
  const result = this.page.getByRole('dialog').getByRole('table', { name: '试运行结果' })
  await expect(result).toBeVisible({ timeout: DATA_TIMEOUT })
  await expect(result.getByRole('row').filter({ hasText: member })).toContainText('不触发')
})

Then(
  'the trial for {string} should show {string}',
  async function (this: BiWorld, member: string, text: string) {
    const result = this.page.getByRole('dialog').getByRole('table', { name: '试运行结果' })
    await expect(result.getByRole('row').filter({ hasText: member })).toContainText(text)
  },
)

When('I add the anomaly condition {string}', async function (this: BiWorld, direction: string) {
  const dialog = this.page.getByRole('dialog')
  const conditions = dialog.getByRole('group', { name: /^条件 \d+$/ })
  const before = await conditions.count()
  await dialog.getByRole('button', { name: '添加判断条件' }).click()
  await expect(conditions).toHaveCount(before + 1)
  await conditions.last().getByLabel('条件类型').selectOption({ label: '异常波动' })
  await conditions.last().getByLabel('方向').selectOption({ label: direction })
})

When('I require {string} of the conditions', async function (this: BiWorld, match: string) {
  await this.page.getByRole('dialog').getByRole('radio', { name: match }).check()
})

When(
  'I start a new monthly anomaly alert {string} on {string}',
  async function (this: BiWorld, name: string, metric: string) {
    await this.page.getByRole('button', { name: '新建告警' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建告警' })
    await dialog.getByLabel('名称').fill(name)
    await dialog.getByLabel('指标').selectOption({ label: metric })
    await dialog.getByRole('radio', { name: '每月 1 日检查上月' }).check()
    await dialog.getByLabel('条件类型').selectOption({ label: '异常波动' })
    await expect(dialog.getByText('至少需要连续 8 个月的数据')).toBeVisible()
  },
)

const alertRow = (w: BiWorld, name: string): Locator =>
  w.page.getByRole('table', { name: '告警' }).getByRole('row').filter({ hasText: name })

Then(
  'the alert {string} should read {string}',
  async function (this: BiWorld, name: string, condition: string) {
    await expect(alertRow(this, name)).toContainText(condition)
  },
)

Then(
  'the latest run of {string} should say {string}',
  async function (this: BiWorld, name: string, text: string) {
    const actions = alertRow(this, name).locator('xpath=following-sibling::tr[1]')
    await actions.getByRole('button', { name: '运行记录' }).click()
    const runs = actions.getByRole('table', { name: '运行记录' })
    await expect(runs.locator('tbody tr').first()).toContainText(text)
    await actions.getByRole('button', { name: '运行记录' }).click()
    await expect(runs).toHaveCount(0)
  },
)

When('I edit the alert {string}', async function (this: BiWorld, name: string) {
  const actions = alertRow(this, name).locator('xpath=following-sibling::tr[1]')
  await actions.getByRole('button', { name: '编辑' }).click()
  await expect(this.page.getByRole('dialog', { name: '编辑告警' })).toBeVisible()
})

Then(
  'the alert dialog should have {int} conditions joined by {string}',
  async function (this: BiWorld, count: number, match: string) {
    const dialog = this.page.getByRole('dialog', { name: '编辑告警' })
    await expect(dialog.getByRole('group', { name: /^条件 \d+$/ })).toHaveCount(count)
    await expect(dialog.getByRole('radio', { name: match })).toBeChecked()
  },
)

When('I save the alert', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog).toBeHidden()
})

When('I set an alert on the widget {string}', async function (this: BiWorld, title: string) {
  const widget = this.page.getByRole('region', { name: title, exact: true })
  await expect(widget.locator('.kpi-value')).toBeVisible({ timeout: DATA_TIMEOUT })
  await widget.getByRole('button', { name: `${title}的更多操作` }).click()
  await widget.getByRole('menuitem', { name: '设置告警' }).click()
})

Then(
  'the alert dialog should watch {string} every week',
  async function (this: BiWorld, metric: string) {
    const dialog = this.page.getByRole('dialog', { name: '新建告警' })
    await expect(dialog.getByLabel('指标').locator('option:checked')).toHaveText(metric)
    await expect(dialog.getByRole('radio', { name: '每周一检查上周' })).toBeChecked()
  },
)

Then('I should not be offered to create an alert', async function (this: BiWorld) {
  await expect(this.page.getByRole('heading', { name: '订阅与告警' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '新建告警' })).toHaveCount(0)
})

const anomaly = (w: BiWorld, rule: string): Locator =>
  w.page.getByRole('table', { name: '异常' }).getByRole('row').filter({ hasText: rule })

Then(
  'the anomaly of {string} should be {string} and {string}',
  async function (this: BiWorld, rule: string, state: string, handling: string) {
    const row = anomaly(this, rule)
    await expect(row).toHaveCount(1)
    await expect(row).toContainText(state)
    await expect(row.getByLabel('处理状态').locator('option:checked')).toHaveText(handling)
  },
)

When(
  'I handle the anomaly of {string} as {string} with the note {string}',
  async function (this: BiWorld, rule: string, handling: string, note: string) {
    const row = anomaly(this, rule)
    await row.getByLabel('处理状态').selectOption({ label: handling })
    await row.getByLabel('处理备注').fill(note)
    const saved = this.page.waitForResponse('**/api/v1/monitor/incidents')
    await row.getByRole('button', { name: '保存' }).click()
    expect((await saved).ok()).toBe(true)
    await expect(row.getByLabel('处理备注')).toHaveValue(note)
    await expect(row.getByRole('button', { name: '保存' })).toBeDisabled()
  },
)

// ------------------------------------------------------------------ messages

When('I open the messages', async function (this: BiWorld) {
  await inboxButton(this).click()
  await expect(this.page.getByRole('heading', { name: '消息', exact: true })).toBeVisible()
})

Then('I should have unread messages', async function (this: BiWorld) {
  await expect(inboxButton(this)).toHaveAccessibleName(/条未读/)
})

Then('I should see the message {string}', async function (this: BiWorld, title: string) {
  await expect(this.page.getByRole('article', { name: new RegExp(`^${title}`) })).not.toHaveCount(0)
})

Then(
  'I can expand the table {string} in the message {string}',
  async function (this: BiWorld, name: string, title: string) {
    const notice = message(this, title)
    const table = notice.getByRole('table', { name, exact: true })
    const toggle = notice.locator('button[aria-expanded]')
    await expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await expect(table).toBeHidden()
    await toggle.press('Enter')
    await expect(table).toBeVisible()
    await expect(notice.getByLabel('未读', { exact: true })).toBeVisible()
    await toggle.press('Space')
    await expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await expect(table).toBeHidden()
    await toggle.click()
    await expect(table).toBeVisible()
  },
)

Then(
  'the message {string} should show {string} but not {string}',
  async function (this: BiWorld, title: string, shown: string, hidden: string) {
    const m = this.page.getByRole('article', { name: new RegExp(`^${title}`) }).first()
    await expect(m).toContainText(shown)
    await expect(m).not.toContainText(hidden)
  },
)

When(
  'I follow {string} in the message {string}',
  async function (this: BiWorld, action: string, title: string) {
    await message(this, title).getByRole('button', { name: action }).click()
  },
)

const analysisRating = (w: BiWorld, title: string): Locator =>
  message(w, title).getByRole('group', { name: '评价自动分析' })

When(
  'I rate the analysis in the message {string} as {string}',
  async function (this: BiWorld, title: string, rating: string) {
    await analysisRating(this, title).getByRole('button', { name: rating, exact: true }).click()
  },
)

Then(
  'the analysis in the message {string} should be rated {string}',
  async function (this: BiWorld, title: string, rating: string) {
    const group = analysisRating(this, title)
    await expect(group).toContainText('已记录你的评价')
    await expect(group.getByRole('button', { name: rating, exact: true })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
  },
)

When('I mark the message {string} as read', async function (this: BiWorld, title: string) {
  const m = this.page.getByRole('article', { name: new RegExp(`^${title}`) }).first()
  await m.getByRole('button', { name: '标为已读' }).click()
})

Then('the message {string} should be read', async function (this: BiWorld, title: string) {
  const m = this.page.getByRole('article', { name: new RegExp(`^${title}`) }).first()
  await expect(m.getByLabel('已读')).toBeVisible()
  await expect(m.getByRole('button', { name: '标为已读' })).toHaveCount(0)
  await expect(m.getByRole('button', { name: '标为未读' })).toBeVisible()
})

When('I filter messages to unread alerts', async function (this: BiWorld) {
  const filter = this.page.getByRole('checkbox', { name: '只看未读' })
  await expect(filter).not.toBeChecked()
  await filter.check()
  await this.page.getByLabel('消息类型').selectOption('ALERT')
  await expect(filter).toBeChecked()
})

Then(
  'the unread list includes {string} but excludes {string}',
  async function (this: BiWorld, unread: string, read: string) {
    await expect(message(this, unread)).toBeVisible()
    await expect(message(this, read)).toHaveCount(0)
    await this.page.screenshot({ path: 'cucumber-report/unread-inbox.png' })
    await useTheme(this.page, 'dark')
    await this.page.setViewportSize({ width: 360, height: 800 })
    await expect(this.page.getByRole('checkbox', { name: '只看未读' })).toBeInViewport()
    await expect(this.page.getByLabel('消息类型')).toBeInViewport()
    const list = this.page.getByRole('region', { name: '消息', exact: true })
    expect(await list.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await this.page.screenshot({ path: 'cucumber-report/unread-inbox-mobile.png' })
  },
)

Then(
  'the unread alerts are empty and I can return to {string}',
  async function (this: BiWorld, title: string) {
    const page = this.page
    await expect(page.getByText('暂无未读消息', { exact: true })).toBeVisible()
    await expect(message(this, title)).toHaveCount(0)
    await expect(page.getByRole('button', { name: '全部标为已读' })).toBeDisabled()
    await page.getByRole('checkbox', { name: '只看未读' }).uncheck()
    await expect(page.getByLabel('消息类型')).toHaveValue('ALERT')
    await expect(message(this, title).getByLabel('已读', { exact: true })).toBeVisible()
  },
)

When('I mark the message {string} as unread', async function (this: BiWorld, title: string) {
  const page = this.page
  await expect(inboxButton(this)).toHaveAccessibleName('消息')
  await page.getByLabel('消息类型').selectOption('ALERT')
  const notice = message(this, title)
  const action = notice.getByRole('button', { name: '标为未读' })
  await expect(action).toBeVisible()
  await page.screenshot({ path: 'cucumber-report/mark-unread.png' })
  await useTheme(page, 'dark')
  await page.setViewportSize({ width: 360, height: 800 })
  await expect(action).toBeInViewport()
  await page.screenshot({ path: 'cucumber-report/mark-unread-mobile.png' })
  await action.click()
  await expect(notice.getByLabel('未读', { exact: true })).toBeVisible()
  await expect(notice.getByRole('button', { name: '标为已读' })).toBeVisible()
  await expect(page.getByLabel('消息类型')).toHaveValue('ALERT')
  await expect(page.getByRole('button', { name: '打开导航，1 条未读消息' })).toBeVisible()
})

Then(
  'the reminder {string} is still unread after reloading',
  async function (this: BiWorld, title: string) {
    const page = this.page
    await page.setViewportSize({ width: 1280, height: 720 })
    await page.reload()
    await expect(inboxButton(this)).toHaveAccessibleName('消息，1 条未读')
    await inboxButton(this).click()
    await page.getByRole('checkbox', { name: '只看未读' }).check()
    await expect(message(this, title).getByLabel('未读', { exact: true })).toBeVisible()
    await expect(page.getByRole('article')).toHaveCount(1)
    await page.getByLabel('消息类型').selectOption('ALERT')
    await expect(message(this, title)).toBeVisible()
  },
)
