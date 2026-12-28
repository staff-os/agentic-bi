import { createServer } from 'node:http'
import { Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, orgNav, useTheme } from './session.steps.ts'

const tab = async (page: Page, label: string) => {
  const nav = page.getByRole('navigation', { name: '诊断范围' })
  const item = nav.getByRole('button', { name: label, exact: true })
  await item.click()
  await expect(item).toHaveAttribute('aria-current', 'page')
}

Then(
  'I can review a delivered answer and close an assigned incident',
  async function (this: BiWorld) {
    const page = this.page
    await expect(page.getByRole('region', { name: '提交趋势' })).toBeVisible()
    await page.getByLabel('统计时段').selectOption('72')
    await expect(page.getByRole('region', { name: '处理与交付' })).toContainText('展示 P95')
    await tab(page, '问数复核')
    const rows = page.getByRole('table', { name: '操作明细' })
    const row = rows.locator('tbody tr').first()
    await expect(row).toContainText('页面已显示')
    await row.getByRole('button', { name: '查看过程' }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByLabel('诊断编号', { exact: true })).toHaveText(
      this.notes.get('id') ?? '',
    )
    await page.keyboard.press('Escape')
    const apply = async (decision: string, basis?: string) => {
      await row.getByRole('button', { name: '处理记录' }).click()
      await dialog.getByLabel('登记事项').selectOption(decision)
      if (basis) {
        await expect(dialog.getByRole('button', { name: '保存记录' })).toBeDisabled()
        await dialog.getByLabel('核对依据').selectOption(basis)
      }
      await dialog.getByRole('button', { name: '保存记录' }).click()
      await expect(dialog).toHaveCount(0)
    }
    await apply('INSUFFICIENT')
    await expect(row).toContainText('证据不足')
    await apply('WRONG', 'CONTROL_REPORT')
    await expect(row).toContainText('已核实错查')
    await apply('CLAIM')
    await expect(row).toContainText('我在处理')
    await page.screenshot({ path: 'cucumber-report/p1-review.png', fullPage: true })
    await tab(page, '运行总览')
    await page.getByLabel('筛选操作记录').selectOption('OPEN')
    await expect(row).toContainText('我在处理')
    await page.screenshot({ path: 'cucumber-report/p1-overview.png', fullPage: true })
    await apply('CLOSED')
    await page.getByLabel('筛选操作记录').selectOption('WRONG')
    await expect(row).toContainText('已处理')
  },
)

Then(
  'I can check data health, downstream impact and scheduled delivery',
  async function (this: BiWorld) {
    const p = this.page
    await tab(p, '数据健康')
    const region = p.getByRole('region', { name: '数据时效与质量' })
    await expect(region).toContainText('质量未通过')
    await expect(p.getByRole('region', { name: '口径与对账' })).toBeVisible()
    await expect(p.getByRole('region', { name: '看板运行' })).toBeAttached()
    await p.screenshot({ path: 'cucumber-report/p1-health.png', fullPage: true })
    await region
      .getByRole('button', { name: /查看影响/ })
      .first()
      .click()
    await expect(p.getByRole('dialog', { name: /当前影响/ })).toBeVisible()
    await p.keyboard.press('Escape')
    await tab(p, '任务投递')
    await expect(p.getByRole('region', { name: '任务与投递诊断' })).toContainText('到期批次')
    await expect(p.getByRole('region', { name: '调度执行' })).toContainText('漏跑')
    await expect(p.getByRole('region', { name: '渠道交付' })).toContainText('重试')
    await p.screenshot({ path: 'cucumber-report/p1-delivery.png', fullPage: true })
  },
)

Then('the desk fits the narrow screen in dark mode', async function (this: BiWorld) {
  const p = this.page
  await useTheme(p, 'dark')
  await p.setViewportSize({ width: 390, height: 844 })
  for (const t of ['运行总览', '问数复核', '模型运行', '数据健康', '任务投递']) {
    await tab(p, t)
    await expect(p.getByRole('status').filter({ hasText: /正在/ })).toHaveCount(0)
    await expect(p.getByRole('alert')).toHaveCount(0)
    const desk = p.getByRole('main', { name: '运行诊断' })
    expect(await desk.evaluate((n) => n.scrollWidth - n.clientWidth)).toBeLessThanOrEqual(1)
    if (t === '运行总览') await p.screenshot({ path: 'cucumber-report/p1-mobile.png' })
  }
})

Then('the operations desk is unavailable to this analyst', async function (this: BiWorld) {
  await openTab(this, '指标目录')
  await expect(orgNav(this).getByRole('button', { name: '运行诊断' })).toHaveCount(0)
})

Then(
  'I can set a model price and inspect a metered browser question',
  async function (this: BiWorld) {
    const page = this.page
    const name = '诊断计量验证'
    const server = createServer((req, res) => {
      req.resume()
      req.on('end', () => {
        res.setHeader('Content-Type', 'application/json')
        const content = JSON.stringify({
          version: 'semq/v1',
          metrics: ['gmv'],
          time: { range: 'last_week' },
        })
        res.end(
          JSON.stringify({
            choices: [{ message: { content } }],
            usage: { prompt_tokens: 20, completion_tokens: 10, total_tokens: 30 },
          }),
        )
      })
    })
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
    try {
      const address = server.address()
      if (!address || typeof address === 'string') throw new Error('未能创建本地替身')
      await openTab(this, '大模型管理')
      await page.getByRole('button', { name: '新增模型' }).click()
      const dialog = page.getByRole('dialog')
      await dialog.getByLabel('供应商').selectOption('Custom')
      await dialog.getByLabel('显示名称').fill(name)
      await dialog.getByLabel('模型名称').fill('meter')
      await dialog.getByLabel('API 地址').fill('http://127.0.0.1:' + address.port + '/v1')
      await dialog.getByLabel('API Key').fill('fixture-only')
      await dialog.getByRole('button', { name: '保存模型' }).click()
      const saved = page.getByRole('article', { name })
      await expect(saved).toBeVisible()
      await openTab(this, '运行诊断')
      await tab(page, '模型运行')
      const row = page
        .getByRole('table', { name: '模型版本对照' })
        .locator('tbody tr')
        .filter({ hasText: name })
        .first()
      await row.getByRole('button', { name: '设置单价' }).click()
      await dialog.getByLabel('输入单价').fill('2')
      await dialog.getByLabel('输出单价').fill('10')
      await dialog.getByRole('button', { name: '保存单价' }).click()
      await expect(row.getByRole('button', { name: '修改单价' })).toBeVisible()
      await openTab(this, '问数')
      const selector = page.getByLabel('问数模型')
      await selector.selectOption({ label: name })
      await page.getByRole('textbox', { name: '问题', exact: true }).fill('上周GMV')
      await page.getByRole('button', { name: '发送', exact: true }).click()
      await expect(page.getByText('解析 · ' + name, { exact: true })).toBeVisible()
      await openTab(this, '运行诊断')
      await tab(page, '模型运行')
      await expect(row).toContainText('0.00014')
      await page.screenshot({ path: 'cucumber-report/p1-model.png', fullPage: true })
      await row.getByRole('button', { name: '查看明细' }).click()
      await expect(dialog).toContainText('可估价')
      await page.keyboard.press('Escape')
      await openTab(this, '大模型管理')
      await saved.getByRole('button', { name: '删除' + name }).click()
      await dialog.getByRole('button', { name: '确认删除' }).click()
      await expect(saved).toHaveCount(0)
    } finally {
      server.close()
    }
  },
)
