import { createServer, type Server } from 'node:http'
import { After, Given, When, Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import { snapshotPort } from '../../test-env.ts'
import type { BiWorld } from '../support/world.ts'
import { openTab } from './session.steps.ts'

const failures = new WeakMap<Page, string[]>()
async function checkPhone(page: Page, name: string) {
  await page.evaluate(async () => {
    const charts = Array.from(document.querySelectorAll('.chart svg'))
    if (!charts.length) return
    await new Promise<void>((resolve) => {
      let prev = '',
        stable = 0,
        frames = 0
      const tick = () => {
        const value = charts.map((e) => e.innerHTML).join('')
        stable = value === prev ? stable + 1 : 0
        prev = value
        if (stable > 10 || ++frames > 125) resolve()
        else requestAnimationFrame(tick)
      }
      tick()
    })
  })
  await page.screenshot({ path: 'cucumber-report/' + name + '.png' })
  const overflow = await page.evaluate(() =>
    Array.from(
      document.querySelectorAll(
        'body,.mine-main,.conversation,.turns,.dashboard-page,.bi-artifact-pane',
      ),
    )
      .filter((el) => el.clientWidth > 0 && el.scrollWidth > el.clientWidth + 2)
      .map((el) => [el.classList[0], el.scrollWidth, el.clientWidth]),
  )
  expect(overflow).toEqual([])
  expect(failures.get(page)).toEqual([])
}

When('I use the phone layout in {string}', async function (this: BiWorld, theme: string) {
  const page = this.page
  const errors: string[] = []
  failures.set(page, errors)
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text())
  })
  await page.setViewportSize({ width: theme === 'dark' ? 360 : 390, height: 800 })
  if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
  await expect(page.getByRole('button', { name: '打开导航' })).toBeVisible()
})
Then(
  'I can switch between the mobile report and the conversation in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const report = page.getByRole('complementary', { name: '研报预览' })
    await expect(page.getByRole('button', { name: '研报视图', exact: true })).toBeVisible({
      timeout: 20000,
    })
    await expect(report).toBeHidden()
    await checkPhone(page, theme + '-chat')
    await page.getByRole('button', { name: '研报视图', exact: true }).click()
    await expect(report).toContainText('GMV')
    await expect(page.getByRole('textbox', { name: '问题', exact: true })).toBeHidden()
    await checkPhone(page, theme + '-report')
    await page.getByRole('button', { name: '返回对话' }).click()
    await expect(page.getByRole('textbox', { name: '问题', exact: true })).toBeInViewport()
    const turns = await page.locator('.turns').boundingBox()
    const form = await page.locator('main.conversation form').last().boundingBox()
    expect(turns && form && turns.y + turns.height <= form.y + 1).toBe(true)
  },
)
When('I use the phone navigation to view dashboards', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '打开导航' }).click()
  const drawer = page.getByRole('dialog', { name: '工作区导航' })
  await drawer.getByRole('button', { name: '我的看板' }).click()
  await expect(drawer).toBeHidden()
})
Then('I can jump to a dashboard widget in {string}', async function (this: BiWorld, theme: string) {
  const page = this.page
  const nav = page.getByRole('navigation', { name: '看板组件导航' })
  await nav.getByRole('button', { name: '上周GMV' }).click()
  const card = page.getByRole('region', { name: '上周GMV', exact: true })
  await expect(card).toBeFocused()
  await expect(card.locator('.kpi-value')).toBeInViewport()
  await checkPhone(page, theme + '-board')
})
When('I request membership of {string}', async function (this: BiWorld, name: string) {
  const page = this.page
  await page.locator('.inbox-button').click()
  await page.getByText('申请部门权限', { exact: true }).click()
  await page.getByLabel('申请加入').selectOption({ label: name })
  await page.getByLabel('申请理由').fill('需要了解南区销售情况')
  await page.getByRole('button', { name: '提交申请' }).click()
  await expect(page.locator('.bi-access-panel')).toContainText('30 天 · 待审批')
})

const accessRow = (page: Page, user: string) =>
  page.getByRole('table', { name: '用户', exact: true }).getByRole('row').filter({ hasText: user })

Then(
  '{string} should have temporary access to {string}',
  async function (this: BiWorld, user: string, group: string) {
    await expect(accessRow(this.page, user)).toContainText(`${group}：临时，到`)
  },
)
When(
  'I take back the temporary access of {string} to {string}',
  async function (this: BiWorld, user: string, group: string) {
    await this.page.getByRole('button', { name: `收回 ${user} 在 ${group} 的临时权限` }).click()
  },
)
Then(
  '{string} should have no temporary access to {string}',
  async function (this: BiWorld, user: string, group: string) {
    await expect(this.page.locator('.people-tab')).toContainText(
      `已收回 ${user} 在「${group}」的临时权限`,
    )
    await expect(accessRow(this.page, user)).not.toContainText(group)
    await expect(accessRow(this.page, user)).not.toContainText('华南')
  },
)
When('I approve the application for {string}', async function (this: BiWorld, name: string) {
  const page = this.page
  await page.getByText('部门权限审批', { exact: true }).click()
  const row = page.locator('.bi-access-panel article').filter({ hasText: name })
  await expect(row).toContainText('alice')
  await row.getByRole('button', { name: '通过' }).click()
  await expect(row).toContainText('已通过')
})

// ------------------------------------------------------------------ external snapshots

const external: { server?: Server; amount: string | null } = { amount: null }

After({ tags: '@snapshot-refresh' }, function () {
  external.server?.closeAllConnections()
  external.server?.close()
  external.server = undefined
})

const refreshPanel = (page: Page) => page.getByRole('region', { name: '快照刷新' })

async function openSource(w: BiWorld, name: string): Promise<void> {
  await openTab(w, '数据源')
  await w.page
    .getByRole('table', { name: '数据源' })
    .getByRole('button', { name, exact: true })
    .click()
  await expect(refreshPanel(w.page)).toBeVisible()
}

Given(
  'a local service provides the external snapshot {string} with the amount {string}',
  async function (this: BiWorld, _name: string, amount: string) {
    external.amount = amount
    const server = createServer((req, res) => {
      if (req.headers.authorization !== 'Bearer fixture-only' || external.amount === null) {
        res.writeHead(503).end()
        return
      }
      res.setHeader('Content-Type', 'application/json')
      if (req.url?.startsWith('/orders')) {
        const changed = { id: 1, amount: Number(external.amount), updated: '2026-12-14 08:00:00' }
        const rest = { id: 2, amount: 5, updated: '2026-12-01 08:00:00' }
        res.end(JSON.stringify(req.url.includes('since=') ? [changed] : [changed, rest]))
        return
      }
      res.end(JSON.stringify([{ shop: '一号店', amount: Number(external.amount) }]))
    })
    external.server = server
    await new Promise<void>((resolve, reject) => {
      server.once('error', reject)
      server.listen(snapshotPort, '127.0.0.1', resolve)
    })
  },
)
When(
  'I import the external snapshot {string} of type {string}',
  async function (this: BiWorld, name: string, type: string) {
    const page = this.page
    await openTab(this, '数据源')
    await page.getByRole('button', { name: '新建数据源' }).click()
    await page.getByRole('button', { name: new RegExp(`^${type}`) }).click()
    await page.getByRole('button', { name: new RegExp(`^${name}`) }).click()
    await expect(page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
    await expect(refreshPanel(page)).toContainText(/每 2 秒自动刷新|未开启定时刷新/)
  },
)
When('I press {string} for the snapshot', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name, exact: true }).click()
  await expect(this.page.getByRole('status').filter({ hasText: /已刷新|已完成/ })).toBeVisible()
})
Then('the snapshot progress should say {string}', async function (this: BiWorld, text: string) {
  await expect(refreshPanel(this.page)).toContainText(text)
})
When('the external service provides the amount {string}', function (amount: string) {
  external.amount = amount
})
When('the external service stops working', function () {
  external.amount = null
})
Then('the snapshot preview should show {string}', async function (this: BiWorld, amount: string) {
  const page = this.page
  await page
    .getByRole('list', { name: '表' })
    .getByRole('button', { name: /uploaded_data/ })
    .click()
  await page.getByRole('button', { name: '预览数据' }).click()
  await expect(page.getByRole('table', { name: '数据预览' })).toContainText(amount)
})
Then('{string} should be refreshed automatically', async function (this: BiWorld, name: string) {
  await expect(async () => {
    await openSource(this, name)
    await expect(refreshPanel(this.page)).toContainText('自动刷新成功', { timeout: 1000 })
  }).toPass({ timeout: 20_000 })
  await this.page.screenshot({ path: 'cucumber-report/snapshot-refreshed.png' })
})
Then(
  '{string} should report repeated refresh failures',
  async function (this: BiWorld, name: string) {
    const page = this.page
    await expect(async () => {
      await openSource(this, name)
      await expect(refreshPanel(page)).toContainText(/已连续失败 \d+ 次/, { timeout: 1000 })
    }).toPass({ timeout: 20_000 })
    const panel = refreshPanel(page)
    await expect(panel).toContainText('自动刷新失败')
    await expect(panel).toContainText('无法读取外部数据')
    await expect(panel).not.toContainText(/127\.0\.0\.1|fixture-only/)
    await page.screenshot({ path: 'cucumber-report/light-snapshot-failed.png' })
    await page.getByRole('button', { name: /切换主题/ }).click()
    await page.screenshot({ path: 'cucumber-report/dark-snapshot-failed.png' })
  },
)
Then(
  'I should have one message about {string} that opens the data source',
  async function (this: BiWorld, name: string) {
    const page = this.page
    await page.getByRole('button', { name: /^消息/ }).click()
    const message = page.getByRole('article', { name: new RegExp(`${name}.*定时刷新失败`) })
    await expect(message).toHaveCount(1)
    await expect(message).toContainText('已保留原快照')
    await page.screenshot({ path: 'cucumber-report/snapshot-message.png' })
    await message.getByRole('button', { name: '查看数据源' }).click()
    await expect(refreshPanel(page)).toBeVisible()
    await page.getByRole('button', { name: '删除', exact: true }).click()
    await page
      .getByRole('dialog', { name: '删除数据源' })
      .getByRole('button', { name: '确认删除' })
      .click()
    await expect(page.getByRole('table', { name: '数据源' })).toBeVisible()
  },
)
