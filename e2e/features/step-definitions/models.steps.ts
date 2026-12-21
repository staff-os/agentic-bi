import { createServer } from 'node:http'
import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, orgNav } from './session.steps.ts'

Then('I cannot access model administration', async function (this: BiWorld) {
  await expect(this.page.getByLabel('问数模型')).toBeVisible()
  await openTab(this, '指标目录')
  await expect(orgNav(this).getByRole('button', { name: '大模型管理' })).toHaveCount(0)
})

When(
  'I configure and select a local test model in {string}',
  { timeout: 60000 },
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const errors: string[] = []
    const calls: string[] = []
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    page.on('pageerror', (e) => errors.push(e.message))
    const server = createServer((req, res) => {
      let body = ''
      req.setEncoding('utf8')
      req.on('data', (s: string) => {
        body += s
      })
      req.on('end', () => {
        if (
          req.headers.authorization !== 'Bearer fixture-only' ||
          req.url !== '/v1/chat/completions'
        ) {
          res.writeHead(401).end()
          return
        }
        const request = JSON.parse(body) as { model: string; messages: { content: string }[] }
        calls.push(request.model)
        const content =
          request.messages[1]?.content === 'OK'
            ? 'OK'
            : JSON.stringify({ version: 'sq/1', metrics: ['gmv'], time: { range: 'last_week' } })
        res.setHeader('Content-Type', 'application/json')
        res.end(
          JSON.stringify({ choices: [{ message: { content } }], usage: { total_tokens: 31 } }),
        )
      })
    })
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
    try {
      const address = server.address()
      if (!address || typeof address === 'string') throw new Error('本地测试服务启动失败')
      if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
      await openTab(this, '大模型管理')
      const name = theme === 'light' ? '经营分析助理' : '运营分析助理'
      await page.getByRole('button', { name: '新增模型' }).click()
      const form = page.getByRole('dialog')
      await form.getByLabel('供应商').selectOption('Custom')
      await form.getByLabel('显示名称').fill(name)
      await form.getByLabel('模型名称').fill('local-test')
      await form.getByLabel('API 地址').fill('http://127.0.0.1:' + address.port + '/v1')
      await form.getByLabel('API Key').fill('fixture-only')
      await form.getByRole('button', { name: '测试连接' }).click()
      await expect(form).toContainText('连接成功')
      await page.screenshot({ path: 'cucumber-report/' + theme + '-model-form.png' })
      await form.getByRole('button', { name: '保存模型' }).click()
      const row = page.getByRole('article', { name })
      await expect(row).toContainText('已启用')
      await row.getByRole('button', { name: '编辑' }).click()
      await expect(form.getByLabel('API Key')).toHaveValue('')
      await form.getByLabel('超时时间').fill('12')
      await form.getByRole('button', { name: '保存模型' }).click()
      await expect(row).toContainText('12 秒')
      await row.getByRole('button', { name: '停用' }).click()
      await expect(row).toContainText('已停用')
      const defaults = page.getByLabel('问数默认模型')
      await expect(defaults.getByRole('option', { name })).toHaveCount(0)
      await row.getByRole('button', { name: '启用', exact: true }).click()
      await expect(row).toContainText('已启用')
      await defaults.selectOption({ label: name })
      await page.getByLabel('归因默认模型').selectOption({ label: name })
      await page.getByRole('button', { name: '保存默认设置' }).click()
      await expect(page.getByText('默认模型已更新')).toBeVisible()
      await openTab(this, '问数')
      const selector = page.getByLabel('问数模型')
      await expect(selector).toContainText('默认 · ' + name)
      await selector.selectOption({ label: name })
      const ask = async () => {
        await page.getByRole('textbox', { name: '问题', exact: true }).fill('上周GMV')
        await page.getByRole('button', { name: '发送', exact: true }).click()
      }
      await ask()
      await expect(page.getByText('解析 · ' + name, { exact: true })).toBeVisible()
      await expect(selector).toBeEnabled()
      const sendButton = page.getByRole('button', { name: '发送', exact: true })
      const [selectBox, sendBox] = await Promise.all([
        selector.boundingBox(),
        sendButton.boundingBox(),
      ])
      expect(Math.abs((selectBox?.y ?? -100) - (sendBox?.y ?? 100))).toBeLessThan(6)
      await page.screenshot({ path: 'cucumber-report/' + theme + '-model-chat.png' })
      await page.getByRole('button', { name: '新建任务' }).click()
      await expect(selector).toHaveValue('')
      await page.locator('button.session').filter({ hasText: '上周GMV' }).first().click()
      await expect(selector.locator('option:checked')).toHaveText(name)
      await selector.selectOption('rules')
      await ask()
      await expect(page.getByText('解析 · 规则引擎', { exact: true })).toBeVisible()
      expect(calls).toEqual(['local-test', 'local-test'])
      await openTab(this, '大模型管理')
      await expect(row).toContainText('31')
      await page.screenshot({ path: 'cucumber-report/' + theme + '-models.png' })
      await row.getByRole('button', { name: '删除' + name }).click()
      await form.getByRole('button', { name: '确认删除' }).click()
      await expect(row).toHaveCount(0)
      await expect(defaults).toHaveValue('rules')
      expect(errors).toEqual([])
    } finally {
      server.closeAllConnections()
      server.close()
    }
  },
)
