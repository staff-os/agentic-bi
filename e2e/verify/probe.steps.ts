import { Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import { writeFile } from 'node:fs/promises'
import path from 'node:path'
import type { BiWorld } from '../features/support/world.ts'
import { E2E_PASSWORD } from '../features/step-definitions/session.steps.ts'
import { baseURL } from '../test-env.ts'

const out = process.env.BI_VERIFY_OUT
async function record(page: Page, id: string, data: object) {
  if (!out) throw Error('请用 bi-verify 启动独立验收')
  await page.screenshot({ path: path.join(out, id + '.png'), fullPage: true })
  await writeFile(path.join(out, id + '.json'), JSON.stringify(data, null, 2) + '\n', {
    flag: 'wx',
  })
}

Then('I record a legitimate clarification', async function (this: BiWorld) {
  const card = this.page.getByRole('region', { name: '需要澄清' }).last()
  await record(this.page, 'comparison', {
    options: await card.getByRole('button').allTextContents(),
  })
})

Then('I verify a single inventory choice', async function (this: BiWorld) {
  const p = this.page
  const card = p.getByRole('region', { name: '需要澄清' }).last()
  await expect(card).toBeVisible({ timeout: 30000 })
  const option = card.getByRole('button').filter({ hasText: '期末库存' })
  await expect(option).toHaveCount(1)
  const label = await option.innerText()
  const table = p.getByRole('table', { name: '查询结果' })
  await expect(table).toHaveCount(0)
  await record(p, 'offered', { label, tables: await table.count() })
  await option.click()
  await expect(p.locator('.bubble.user')).toHaveCount(2)
  const turn = p.locator('.turn').last()
  const next = turn.getByRole('region', { name: '需要澄清' })
  const result = turn.getByRole('table', { name: '查询结果' })
  await expect(next.or(result).first()).toBeVisible({ timeout: 30000 })
  const repeat = await next.isVisible()
  const fields = await turn
    .getByRole('list', { name: '理解为' })
    .getByRole('listitem')
    .allInnerTexts()
  const columns = await result.getByRole('columnheader').allInnerTexts()
  const reason = repeat ? await next.innerText() : ''
  const rows = await result.locator('tbody tr').count()
  await record(p, 'choice', { repeat, reason, columns, fields, rows })
  expect(repeat).toBe(false)
  expect(label).toBe('上周各品类的期末库存')
  expect(rows).toBe(3)
  expect(columns).toContain('品类')
  expect(columns.join()).toContain('期末库存')
  expect(fields.join()).toContain('按品类拆分')
  expect(fields.join()).toContain('上周')
})

Then(
  'I verify the test gateway for {string} as {string}',
  async function (this: BiWorld, user: string, role: string) {
    const { page } = await this.actor(user)
    const origin = new URL(baseURL).origin
    const login = await page.request.post('/api/v1/auth/login', {
      headers: { 'X-Requested-With': 'fetch' },
      data: { username: user, password: E2E_PASSWORD },
    })
    expect(login.ok()).toBe(true)
    const { token } = await login.json()
    const headers = { authorization: 'Bearer ' + token }
    const me = await page.request.get('/api/v1/auth/me', { headers })
    expect(me.ok()).toBe(true)
    const roles: string[] = (await me.json()).roles
    expect(roles).toContain(role)
    const admin = roles.includes('admin')
    expect(admin).toBe(role === 'admin')
    const api = await page.request.get('/api/v1/diagnostics/overview?hours=24&filter=ALL&page=0', {
      headers,
    })
    // 仅在回环地址模拟网关，浏览器不写入本地令牌。
    await page.route(origin + '/apps/bi/**', async (route) => {
      const response = await route.fetch({ url: route.request().url().replace('/apps/bi/', '/') })
      await route.fulfill({ response })
    })
    await page.route(origin + '/api/bi/api/v1/**', (route) =>
      route.continue({
        url: route.request().url().replace('/api/bi/', '/'),
        headers: { ...route.request().headers(), ...headers },
      }),
    )
    await page.goto('/apps/bi/')
    await page
      .getByRole('navigation', { name: '主导航' })
      .getByRole('button', { name: '企业', exact: true })
      .click()
    const nav = page.getByRole('navigation', { name: '企业导航' })
    await expect(nav.getByRole('button', { name: '指标目录' })).toBeVisible()
    const entry = nav.getByRole('button', { name: '运行诊断' })
    expect(await page.evaluate(() => sessionStorage.getItem('bi.token'))).toBeNull()
    const visible = await entry.isVisible()
    if (visible && admin) {
      await entry.click()
      for (const name of ['提交趋势', '处理与交付'])
        await expect(page.getByRole('region', { name })).toBeVisible()
    }
    await record(page, role, { admin, visible, api: api.status(), overview: visible && admin })
    expect(visible).toBe(admin)
    expect(api.status()).toBe(admin ? 200 : 403)
  },
)
