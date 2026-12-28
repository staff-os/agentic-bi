import { expectSourceDeleted, sourceAction } from './datasource.steps.ts'
import { createServer, type Server } from 'node:http'
import { After, Given, When, Then, type DataTable } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import { baseURL, pushPort } from '../../test-env.ts'
import type { BiWorld } from '../support/world.ts'
import { openTab, signInWithPassword, useTheme } from './session.steps.ts'

async function verifyForm(page: Page, theme: string, name: string) {
  const form = page.getByRole('form', { name })
  await expect(form).toBeVisible()
  const bounds = await form.evaluate((f) => {
    const box = f.getBoundingClientRect()
    const controls = [...f.querySelectorAll('input,select')].map((el) => el.getBoundingClientRect())
    return controls.every(
      (c, i) =>
        c.left >= box.left - 1 &&
        c.right <= box.right + 1 &&
        c.width > 0 &&
        controls
          .slice(i + 1)
          .every(
            (o) => o.left >= c.right || o.right <= c.left || o.top >= c.bottom || o.bottom <= c.top,
          ),
    )
  })
  expect(bounds).toBe(true)
  await page.screenshot({ path: 'cucumber-report/' + theme + '-' + name + '.png', fullPage: true })
}

When('I manage a weekly report in {string}', async function (this: BiWorld, theme: string) {
  const page = this.page
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text())
  })
  await useTheme(page, theme)
  await openTab(this, '订阅与告警')
  await page.getByRole('tab', { name: '经营报告' }).click()
  await page.getByRole('button', { name: '新建报告' }).click()
  await page.getByLabel('报告标题').fill('测试周报' + theme)
  await page.getByRole('checkbox', { name: 'GMV', exact: true }).check()
  await page.getByRole('checkbox', { name: '渠道', exact: true }).check()
  // 默认按收件人自己的权限生成，接收人只能是账号，不能填写邮箱。
  await expect(page.getByLabel('数据权限')).toHaveValue('recipient')
  await expect(page.getByLabel('收件邮箱')).toHaveCount(0)
  await page.getByLabel('添加收件人').selectOption('sam')
  await verifyForm(page, theme, '新建报告')
  await page.getByRole('button', { name: '保存报告' }).click()
  const row = page.getByRole('article').filter({ hasText: '测试周报' + theme })
  await expect(row, errors.join(' ')).toBeVisible()
  await row.getByRole('button', { name: /查看血缘/ }).click()
  const lineage = page.getByRole('dialog', { name: /数据血缘/ })
  await expect(lineage).toContainText('GMV')
  await expect(lineage).toContainText('交易渠道日汇总')
  await page.keyboard.press('Escape')
  await expect(lineage).toHaveCount(0)
  await row.getByRole('button', { name: '暂停' }).click()
  await expect(row).toContainText('已暂停')
  await row.getByRole('button', { name: '恢复' }).click()
  await expect(row).toContainText('下次运行')
  await row.getByRole('button', { name: '立即运行' }).click()
  await expect(row).toContainText('等待投递')
  await expect(row).toContainText('已入队')
  await row.getByRole('button', { name: '删除', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '删除报告任务' })
  await expect(dialog).toContainText('测试周报' + theme)
  await expect(dialog).toContainText('已入队的消息仍会投递')
  await dialog.screenshot({ path: 'cucumber-report/' + theme + '-delete-report.png' })
  await dialog.getByRole('button', { name: '确认删除' }).click()
  await expect(row).toHaveCount(0)
  expect(errors).toEqual([])
})

Then('I can preview an uploaded CSV in {string}', async function (this: BiWorld, theme: string) {
  const page = this.page
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text())
  })
  await openTab(this, '数据源')
  await page.getByRole('button', { name: '新建数据源' }).click()
  await page.getByRole('button', { name: /Excel \/ CSV 上传/ }).click()
  const form = page.getByRole('form', { name: '导入文件' })
  await form.getByLabel('显示名称').fill('设备流量')
  await form.getByLabel('标识', { exact: true }).fill('traffic_' + theme)
  await form.getByLabel('选择文件').setInputFiles({
    name: 'traffic.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('日期,设备,流量\n2026-12-10,路由器,23'),
  })
  await verifyForm(page, theme, '导入文件')
  await form.getByRole('button', { name: '导入并预览' }).click()
  await page
    .getByRole('list', { name: '表', exact: true })
    .getByRole('button', { name: /uploaded_data/ })
    .click()
  await page.getByRole('button', { name: '预览数据' }).click()
  await expect(page.getByRole('table', { name: '数据预览' })).toContainText('路由器')
  for (const replace of [false, true]) {
    await page.getByRole('button', { name: '更新文件' }).click()
    const update = page.getByRole('form', { name: '更新文件' })
    if (replace) {
      await update.getByLabel('更新方式').selectOption('REPLACE')
      await update.getByRole('checkbox', { name: '我确认替换全部原数据' }).check()
    }
    await update.getByLabel('选择更新文件').setInputFiles({
      name: 'new.csv',
      mimeType: 'text/csv',
      buffer: Buffer.from('日期,设备,流量\n2026-12-11,交换机,' + (replace ? '72' : '15')),
    })
    await verifyForm(page, theme, '更新文件')
    await update.getByRole('button', { name: replace ? '确认覆盖' : '确认追加' }).click()
    await expect(page.getByText('文件已更新，共 ' + (replace ? 1 : 2) + ' 行数据')).toBeVisible()
    await page
      .getByRole('list', { name: '表', exact: true })
      .getByRole('button', { name: /uploaded_data/ })
      .click()
    await page.getByRole('button', { name: '预览数据' }).click()
    const result = page.getByRole('table', { name: '数据预览' })
    await expect(result).toContainText('交换机')
    if (replace) {
      await expect(result).not.toContainText('路由器')
    } else {
      await expect(result).toContainText('路由器')
    }
  }
  await sourceAction(this, '删除')
  await page.getByRole('button', { name: '确认删除' }).click()
  await expect(page.getByRole('button', { name: '新建数据源' })).toBeVisible()
  await expectSourceDeleted(page, 'traffic_' + theme)
  expect(errors).toEqual([])
})

When(
  'I review a sample withheld report in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    if (theme === 'dark') await useTheme(page, theme)
    // 浏览器使用固定的待审记录。真实权限、复核事务和发件箱由后端集成测试验证。
    let decision: { approve: boolean; note: string } | undefined
    await page.route('**/api/v1/schedules/reviews', (route) =>
      route.fulfill({
        json: [
          {
            id: 'sample',
            scheduleId: 'sample-plan',
            title: '设备运行周报',
            owner: 'sam',
            state: decision ? 'REJECTED' : 'PENDING',
            createdAt: '2026-12-11T08:00:00Z',
            canReview: true,
            body: '流量尚待确认',
            issues: ['缺少依据'],
            note: decision?.note,
          },
        ],
      }),
    )
    await page.route('**/api/v1/schedules/reviews/sample', (route) => {
      decision = route.request().postDataJSON() as { approve: boolean; note: string }
      return route.fulfill({ json: { state: 'REJECTED' } })
    })
    await page.route('**/api/v1/schedules/sample-plan/*', (route) => route.fulfill({ json: [] }))
    await openTab(this, '订阅与告警')
    await page.getByRole('tab', { name: '经营报告' }).click()
    await page.getByText(/人工复核 · 待处理/).click()
    await page.getByText('查看未通过的原文').click()
    await expect(page.getByText('流量尚待确认')).toBeVisible()
    const reject = page.getByRole('button', { name: '驳回', exact: true })
    await expect(reject).toBeDisabled()
    await page.getByLabel('复核意见').fill('请核实来源')
    await verifyForm(page, theme, '复核设备运行周报')
    await reject.click()
    await expect(page.getByText('已驳回，报告未发送')).toBeVisible()
    expect(decision).toEqual({ approve: false, note: '请核实来源' })
    expect(errors).toEqual([])
  },
)

// ------------------------------------------------------------------ enterprise messages

/** A robot stand-in on the loopback address, keyed by request path. */
const robots: { server?: Server; received: Map<string, string[]>; rejecting: string } = {
  received: new Map(),
  rejecting: '',
}

After({ tags: '@report-push' }, function () {
  robots.server?.closeAllConnections()
  robots.server?.close()
  robots.server = undefined
})

const reportRow = (w: BiWorld, name: string) =>
  w.page.getByRole('article').filter({ has: w.page.getByRole('heading', { name, exact: true }) })

const pushedText = (robot: string): string => {
  const body = JSON.parse(robots.received.get(robot)?.at(-1) ?? '{}') as {
    text?: { content: string }
    content?: { text: string }
  }
  return body.text?.content ?? body.content?.text ?? ''
}

Given(
  'a local service receives enterprise messages but {string} rejects them',
  async function (robot: string) {
    robots.received.clear()
    robots.rejecting = robot
    const server = createServer((req, res) => {
      const key = (req.url ?? '/').slice(1)
      let body = ''
      req.on('data', (chunk: Buffer) => (body += chunk.toString('utf8')))
      req.on('end', () => {
        robots.received.set(key, [...(robots.received.get(key) ?? []), body])
        const code = key === robots.rejecting ? 1 : 0
        res.setHeader('Content-Type', 'application/json')
        res.end(JSON.stringify({ errcode: code, code }))
      })
    })
    robots.server = server
    await new Promise<void>((resolve, reject) => {
      server.once('error', reject)
      server.listen(pushPort, '127.0.0.1', resolve)
    })
  },
)

When(
  'I schedule the weekly report {string} for enterprise channels in {string}',
  async function (this: BiWorld, name: string, theme: string) {
    const page = this.page
    if (theme === 'dark') await useTheme(page, theme)
    await openTab(this, '订阅与告警')
    await page.getByRole('tab', { name: '经营报告' }).click()
    await page.getByRole('button', { name: '新建报告' }).click()
    const form = page.getByRole('form', { name: '新建报告' })
    await form.getByLabel('报告标题').fill(name)
    await form.getByRole('checkbox', { name: 'GMV', exact: true }).check()
    await form.getByRole('checkbox', { name: '渠道', exact: true }).check()
    await form.getByLabel('数据权限').selectOption('owner')
    // 渠道只在所有接收人都已绑定时可选。
    await expect(form.getByRole('checkbox', { name: '企业微信' })).toBeDisabled()
    await form.getByLabel('添加收件人').selectOption('bob')
    await expect(form.getByRole('checkbox', { name: '企业微信' })).toBeDisabled()
    await form.getByRole('button', { name: '移除收件人 bob' }).click()
    await form.getByLabel('添加收件人').selectOption('sam')
    for (const channel of ['企业微信', '钉钉', '飞书']) {
      await form.getByRole('checkbox', { name: channel }).check()
    }
    await expect(form.getByRole('checkbox', { name: 'Webhook' })).toBeDisabled()
    await form.getByRole('checkbox', { name: '邮件' }).uncheck()
    await expect(form.getByLabel('收件邮箱')).toHaveCount(0)
    await verifyForm(page, theme, '新建报告')
    await page.getByRole('button', { name: '保存报告' }).click()
    await expect(reportRow(this, name)).toContainText('企业微信、钉钉、飞书')
    const switchAccess = reportRow(this, name).getByRole('button', { name: '改为按收件人权限生成' })
    await switchAccess.click()
    const dialog = page.getByRole('dialog', { name: '改为按收件人权限生成' })
    await expect(dialog).toContainText('切换后无法改回')
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(switchAccess).toBeFocused()
  },
)

When('I run the weekly report {string}', async function (this: BiWorld, name: string) {
  const row = reportRow(this, name)
  await row.getByRole('button', { name: '立即运行' }).click()
  await expect(row).toContainText('已入队')
})

Then(
  'the latest run of {string} should show in {string}:',
  async function (this: BiWorld, name: string, theme: string, table: DataTable) {
    const row = reportRow(this, name)
    const run = row.getByRole('status').getByRole('listitem').first()
    for (const [channel, state] of table.rows()) {
      await expect(async () => {
        await row.getByRole('button', { name: '刷新记录' }).click()
        await expect(run).toContainText(`${channel ?? ''} · ${state ?? ''} 1`, { timeout: 1000 })
      }).toPass({ timeout: 20_000 })
    }
    await this.page.screenshot({
      path: `cucumber-report/${theme}-report-channels.png`,
      fullPage: true,
    })
  },
)

Then(
  'each enterprise message about {string} should carry a summary or reminder and a link',
  function (this: BiWorld, name: string) {
    const link = /http:\/\/localhost:\d+\/\?report=rep_\w+$/
    const wecom = pushedText('wecom')
    expect(wecom).toContain(name)
    expect(wecom).toContain('GMV')
    expect(wecom).toMatch(link)
    expect(wecom).not.toContain('\n- ')
    expect(pushedText('feishu')).toContain('有新的经营报告')
    expect(pushedText('feishu')).not.toContain('GMV')
    expect(pushedText('feishu')).toMatch(link)
    expect(robots.received.get('wecom')).toHaveLength(1)
    expect(robots.received.get('feishu')).toHaveLength(1)
    this.notes.set('report link', link.exec(wecom)?.[0] ?? '')
  },
)

Then(
  'the link should ask {string} to sign in and then open {string} in full in {string}',
  async function (this: BiWorld, user: string, name: string, theme: string) {
    await this.actor(`${user} on the phone`)
    const page = this.page
    await page.setViewportSize({ width: 390, height: 800 })
    await page.goto(this.notes.get('report link') ?? '')
    await expect(page.getByLabel('账号')).toBeVisible()
    await expect(page.getByText(name)).toHaveCount(0)
    // Before signing in there is no account menu; the sign-in page has its own switch.
    if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
    await signInWithPassword(this, user)
    const report = page.getByRole('dialog', { name: '报告全文' })
    await expect(report).toContainText(name)
    await expect(report).toContainText('\n- ')
    await page.screenshot({ path: `cucumber-report/${theme}-report-full.png` })
    await report.getByRole('button', { name: '关闭弹窗' }).click()
    await expect(report).toHaveCount(0)
    // The dialog's close event, which clears the address, fires just after it is hidden.
    await expect.poll(() => new URL(page.url()).search).toBe('')
  },
)

Then(
  'the link should not open the report for {string}',
  async function (this: BiWorld, user: string) {
    await this.actor(user)
    await this.page.goto(this.notes.get('report link') ?? '')
    await signInWithPassword(this, user)
    await expect(this.page.getByRole('dialog', { name: '报告全文' })).toContainText(
      '报告不存在、已删除或无权查看',
    )
  },
)

// ------------------------------------------------------------------ one report per recipient

When(
  'I schedule the weekly report {string} by {string} for {string} and {string}',
  async function (this: BiWorld, name: string, dimension: string, one: string, other: string) {
    const page = this.page
    await openTab(this, '订阅与告警')
    await page.getByRole('tab', { name: '经营报告' }).click()
    await page.getByRole('button', { name: '新建报告' }).click()
    const form = page.getByRole('form', { name: '新建报告' })
    await form.getByLabel('报告标题').fill(name)
    await form.getByRole('checkbox', { name: 'GMV', exact: true }).check()
    await form.getByRole('checkbox', { name: dimension, exact: true }).check()
    for (const user of [one, other]) await form.getByLabel('添加收件人').selectOption(user)
    await page.getByRole('button', { name: '保存报告' }).click()
    await expect(reportRow(this, name)).toContainText('按每位接收人自己的权限生成')
  },
)

When(
  'I schedule the daily report {string} by {string}',
  async function (this: BiWorld, name: string, dimension: string) {
    const page = this.page
    await openTab(this, '订阅与告警')
    await page.getByRole('tab', { name: '经营报告' }).click()
    await page.getByRole('button', { name: '新建报告' }).click()
    const form = page.getByRole('form', { name: '新建报告' })
    await form.getByLabel('报告标题').fill(name)
    await form.getByLabel('报告周期').selectOption('month')
    await expect(form.getByLabel('发送日')).toHaveValue('1')
    await form.getByLabel('报告周期').selectOption('day')
    await expect(form.getByLabel('发送日')).toHaveCount(0)
    await expect(form.getByLabel('报告周期')).toHaveAccessibleDescription(/昨天.*上周同一天/)
    await form.getByRole('checkbox', { name: 'GMV', exact: true }).check()
    await form.getByRole('checkbox', { name: dimension, exact: true }).check()
    await form.getByLabel('添加收件人').selectOption('alice')
    await page.getByRole('button', { name: '保存报告' }).click()
    await expect(reportRow(this, name)).toContainText('日报 · 每天 09:00')
  },
)

Then(
  'my copy of the report {string} should be about {string}',
  async function (this: BiWorld, name: string, period: string) {
    await reportRow(this, name).getByRole('button', { name: '查看我的报告' }).first().click()
    await expect(this.page.getByRole('dialog', { name: '报告全文' })).toContainText(period)
  },
)

Then(
  'the run of {string} should list these recipients without a report I can open:',
  async function (this: BiWorld, name: string, table: DataTable) {
    const row = reportRow(this, name)
    const list = row.getByRole('list', { name: '各接收人的结果' })
    const [response] = await Promise.all([
      this.page.waitForResponse((r) => r.url().endsWith('/deliveries')),
      row.getByRole('button', { name: '刷新记录' }).click(),
    ])
    const [latest] = (await response.json()) as {
      recipients: { user: string; reportId: string }[]
    }[]
    for (const [user, state] of table.rows()) {
      await expect(list.getByRole('listitem').filter({ hasText: user })).toContainText(state ?? '')
      const own = latest?.recipients.find((r) => r.user === user)
      this.notes.set(`report of ${user ?? ''}`, `${baseURL}/?report=${own?.reportId ?? ''}`)
    }
    await expect(list.getByRole('button', { name: '查看我的报告' })).toHaveCount(0)
  },
)

Then(
  "{string} should see {string} but not {string} from the link of {string}'s report",
  async function (this: BiWorld, user: string, shown: string, hidden: string, whose: string) {
    await this.actor(user)
    await this.page.goto(this.notes.get(`report of ${whose}`) ?? '')
    await signInWithPassword(this, user)
    const report = this.page.getByRole('dialog', { name: '报告全文' })
    await expect(report).toContainText(`按 ${user} 的数据权限计算`)
    await expect(report).toContainText(shown)
    await expect(report).not.toContainText(hidden)
  },
)
