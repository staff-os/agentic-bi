import { When, Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab } from './session.steps.ts'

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
  if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
  await expect(page.getByRole('button', { name: /切换主题/ })).toHaveAccessibleName(
    theme === 'dark' ? /深色主题/ : /浅色主题/,
  )
  await openTab(this, '订阅与告警')
  await page.getByRole('tab', { name: '经营周报' }).click()
  await page.getByRole('button', { name: '新建周报' }).click()
  await page.getByLabel('周报标题').fill('测试周报' + theme)
  await page.getByRole('checkbox', { name: 'GMV', exact: true }).check()
  await page.getByRole('checkbox', { name: '渠道', exact: true }).check()
  await page.getByLabel('收件邮箱').fill('test@example.org')
  await verifyForm(page, theme, '新建周报')
  await page.getByRole('button', { name: '保存周报' }).click()
  const row = page.getByRole('article').filter({ hasText: '测试周报' + theme })
  await expect(row, errors.join(' ')).toBeVisible()
  await row.getByRole('button', { name: '暂停' }).click()
  await expect(row).toContainText('已暂停')
  await row.getByRole('button', { name: '恢复' }).click()
  await expect(row).toContainText('下次运行')
  await row.getByRole('button', { name: '立即运行' }).click()
  await expect(row).toContainText('等待投递')
  await expect(row).toContainText('已入队')
  await row.getByRole('button', { name: '删除', exact: true }).click()
  await row.getByRole('button', { name: '确认删除' }).click()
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
  await page.getByRole('button', { name: /uploaded_data/ }).click()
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
    await page.getByRole('button', { name: /uploaded_data/ }).click()
    await page.getByRole('button', { name: '预览数据' }).click()
    const result = page.getByRole('table', { name: '数据预览' })
    await expect(result).toContainText('交换机')
    if (replace) {
      await expect(result).not.toContainText('路由器')
    } else {
      await expect(result).toContainText('路由器')
    }
  }
  await page.getByRole('button', { name: '删除', exact: true }).click()
  await page.getByRole('button', { name: '确认删除' }).click()
  await expect(page.getByRole('button', { name: '新建数据源' })).toBeVisible()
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
    if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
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
    await page.getByRole('tab', { name: '经营周报' }).click()
    await page.getByText(/人工复核 · 待处理/).click()
    await page.getByText('查看未通过的原文').click()
    await expect(page.getByText('流量尚待确认')).toBeVisible()
    const reject = page.getByRole('button', { name: '驳回', exact: true })
    await expect(reject).toBeDisabled()
    await page.getByLabel('复核意见').fill('请核实来源')
    await verifyForm(page, theme, '复核设备运行周报')
    await reject.click()
    await expect(page.getByText('已驳回，未发送邮件')).toBeVisible()
    expect(decision).toEqual({ approve: false, note: '请核实来源' })
    expect(errors).toEqual([])
  },
)
