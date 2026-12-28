import { Given, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { baseURL } from '../../test-env.ts'
import { E2E_PASSWORD } from './session.steps.ts'

Given('I enter through the test portal as {string}', async function (this: BiWorld, user: string) {
  const { page } = await this.actor(user)
  // 模拟网关剥离挂载前缀并附带服务端身份；页面本身没有本地令牌。
  const origin = new URL(baseURL).origin
  const login = await page.request.post('/api/v1/auth/login', {
    headers: { 'X-Requested-With': 'fetch' },
    data: { username: user, password: E2E_PASSWORD },
  })
  expect(login.ok()).toBe(true)
  const { token } = (await login.json()) as { token: string }
  await page.route(origin + '/apps/bi/**', async (route) => {
    const response = await route.fetch({ url: route.request().url().replace('/apps/bi/', '/') })
    await route.fulfill({ response })
  })
  await page.route(origin + '/api/bi/api/v1/**', (route) => {
    const request = route.request()
    return route.continue({
      url: request.url().replace('/api/bi/', '/'),
      headers: { ...request.headers(), authorization: 'Bearer ' + token },
    })
  })
  await page.goto('/apps/bi/')
  await expect(page).toHaveURL(origin + '/apps/bi/')
  await expect(page.getByRole('navigation', { name: '主导航' })).toBeVisible()
})

Then('the portal shows the operations overview', async function (this: BiWorld) {
  await expect(this.page.getByRole('region', { name: '提交趋势' })).toBeVisible()
  await expect(this.page.getByRole('region', { name: '处理与交付' })).toBeVisible()
})

Given('I record {string} delivery for diagnostics', async function (this: BiWorld, mode: string) {
  const page = this.page
  this.notes.set('renders', '0')
  page.on('response', (res) => {
    if (res.url().endsWith('/messages') && res.status() === 202) {
      this.notes.set('id', res.headers()['x-operation-id'] ?? '')
    }
    if (res.url().endsWith('/receipt') && res.status() === 204) {
      const receipt = res.request().postDataJSON() as { kind: string; mode: string }
      if (receipt.kind === 'rendered') {
        this.notes.set('receipt', res.url())
        this.notes.set('mode', receipt.mode)
        this.notes.set('renders', String(Number(this.notes.get('renders')) + 1))
      }
    }
  })
  if (mode !== 'recovery') return
  // 截断首条连接，只回放服务端实际落库的第一条消息。续连走真实后端。
  await page.route(
    '**/sessions/*/events',
    async (route) => {
      const request = route.request()
      const url = request.url().replace(/events$/, 'history')
      let first: { seq: number; type: string } | undefined
      await expect
        .poll(async () => {
          const history = await page.request.get(url, {
            headers: { Authorization: request.headers().authorization },
          })
          first = (await history.json())[0]
          return first?.type
        })
        .toBe('user_message')
      await route.fulfill({
        contentType: 'text/event-stream',
        body: 'id: 1\nevent: user_message\ndata: ' + JSON.stringify(first) + '\n\n',
      })
    },
    { times: 1 },
  )
})

Then(
  'the last operation records one {string} rendering',
  async function (this: BiWorld, mode: string) {
    await expect.poll(() => this.notes.get('mode')).toBe(mode)
    expect(this.notes.get('renders')).toBe('1')
    expect(this.notes.get('id')).toMatch(/^[0-9a-f-]{36}$/)
    expect(this.notes.get('receipt')).toContain('/operations/' + this.notes.get('id') + '/receipt')
  },
)

Then(
  "I can inspect the last question's processing time in {string}",
  async function (this: BiWorld, theme: string) {
    const page = this.page
    await page.locator('.turn').last().getByRole('button', { name: '查看处理过程' }).click()
    const panel = page.getByRole('dialog', { name: '处理过程' })
    await expect(panel.getByLabel('诊断编号', { exact: true })).toHaveText(
      this.notes.get('id') ?? '',
    )
    await expect(panel.getByRole('button', { name: '复制诊断编号' })).toBeVisible()
    await expect(panel).toContainText('页面已显示')
    await expect(panel).toContainText('已返回数据')
    await expect(panel).toContainText('编译查询')
    await expect(panel).toContainText('提交到完整显示')
    await page.screenshot({ path: 'cucumber-report/diagnostics-' + theme + '.png' })
  },
)

Then('I can diagnose that operation without reading the question', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('textbox', { name: '诊断编号' }).fill(this.notes.get('id') ?? '')
  await page.getByRole('button', { name: '查诊断' }).click()
  const summary = page.getByRole('region', { name: '处理过程' })
  await expect(summary).toContainText('页面已显示')
  await expect(summary).toContainText('已返回数据')
  await expect(summary).not.toContainText('GMV')
  await expect(summary).not.toContainText('alice')
  await expect(summary).not.toContainText('ds_trade')
})
