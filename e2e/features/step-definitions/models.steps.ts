import { createServer } from 'node:http'
import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, orgNav, useTheme } from './session.steps.ts'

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
            : JSON.stringify({ version: 'semq/v1', metrics: ['gmv'], time: { range: 'last_week' } })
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
      if (theme === 'dark') await useTheme(page, theme)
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
      const nextMessage = page.waitForRequest('**/sessions/*/messages')
      await ask()
      expect((await nextMessage).postDataJSON()).toMatchObject({ modelId: 'rules' })
      await expect(page.getByText('解析 · 规则引擎', { exact: true })).toBeVisible()
      await expect(selector).toBeEnabled()
      const replies = page.getByRole('article', { name: '智析助手的回复' })
      await expect(replies).toHaveCount(2)
      await expect(replies.first()).toContainText('解析 · ' + name)
      await expect(replies.last()).toContainText('解析 · 规则引擎')
      // 实时回复和重新进入后的历史必须一致，不能靠刷新补齐丢失的事件。
      await page.getByRole('button', { name: '新建任务' }).click()
      await expect(selector).toHaveValue('')
      await page.locator('button.session').filter({ hasText: '上周GMV' }).first().click()
      await expect(selector).toHaveValue('rules')
      await expect(replies).toHaveCount(2)
      await expect(replies.last()).toContainText('解析 · 规则引擎')
      expect(calls).toEqual(['local-test', 'local-test'])
      await openTab(this, '大模型管理')
      await expect(row).toContainText('31')
      await page.screenshot({ path: 'cucumber-report/' + theme + '-models.png' })
      await row.getByRole('button', { name: '删除' + name }).click()
      await expect(form).toHaveAccessibleName('删除模型')
      await expect(form).toContainText(name)
      await expect(form).toContainText('调用统计将一并删除')
      await form.screenshot({ path: 'cucumber-report/' + theme + '-delete-model.png' })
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

When(
  'I manage an isolated embedding service in {string}',
  { timeout: 60000 },
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const errors: string[] = []
    const requests: number[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    const service = createServer((req, res) => {
      let body = ''
      req.setEncoding('utf8')
      req.on('data', (chunk: string) => {
        body += chunk
      })
      req.on('end', () => {
        const data = JSON.parse(body) as { model: string; input: string[] }
        if (
          req.url !== '/v1/embeddings' ||
          data.model !== 'embedding-test' ||
          req.headers.authorization !== 'Bearer fixture-only'
        ) {
          res.writeHead(400).end()
          return
        }
        requests.push(data.input.length)
        res.setHeader('Content-Type', 'application/json')
        res.end(
          JSON.stringify({
            data: data.input.map((text, index) => ({
              index,
              embedding: text.includes('gmv') || text === '验收销售' ? [1, 0, 0] : [0, 0, 1],
            })),
          }),
        )
      })
    })
    await new Promise<void>((resolve) => service.listen(0, '127.0.0.1', resolve))
    try {
      const address = service.address()
      if (!address || typeof address === 'string') throw new Error('测试服务启动失败')
      if (theme === 'dark') await useTheme(page, theme)
      const button = (name: string) => page.getByRole('button', { name, exact: true })
      await openTab(this, '大模型管理')
      await button('向量模型（Embedding）').click()
      const panel = page.getByRole('region', { name: '向量模型配置' })
      const url = 'http://127.0.0.1:' + address.port
      await panel.getByLabel('API 地址').fill(url + '/v1/')
      await panel.getByLabel('模型名称').fill('embedding-test')
      await panel.getByLabel('API Key').fill('fixture-only')
      await button('测试连接').click()
      await expect(panel).toContainText('连接成功 · 3 维')
      await expect(panel.locator('strong')).toHaveText('本地文本向量')
      await button('保存配置').click()
      await expect(panel).toContainText('已启用 embedding-test')
      await expect(panel.getByLabel('API Key')).toHaveValue('')
      await expect(panel.getByLabel('API 地址')).toHaveValue(url + '/v1/embeddings')
      await button('测试连接').click()
      await expect(panel).toContainText('连接成功 · 3 维')
      await openTab(this, '指标目录')
      await button('语义检索').click()
      await page.getByLabel('搜索指标').fill('验收销售')
      await expect(page.getByText(/按相关度显示/)).toContainText('embedding-test')
      await expect(
        page.getByRole('table', { name: '指标', exact: true }).locator('tbody tr').first(),
      ).toContainText('GMV')
      expect(requests).toContain(1)
      expect(requests.some((n) => n > 2)).toBe(true)
      await openTab(this, '大模型管理')
      await button('向量模型（Embedding）').click()
      await button('停用向量模型').click()
      await expect(panel).toContainText('已停用外部向量模型')
      await button('清除配置').click()
      await button('确认清除').click()
      await expect(panel).toContainText('已清除本租户的向量模型配置')
      expect(errors).toEqual([])
    } finally {
      service.closeAllConnections()
      service.close()
    }
  },
)
