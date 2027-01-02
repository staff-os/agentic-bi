/**
 * 两个历史缺陷的对照用例。观察先落盘再断言，缺陷版本也会留下完整记录。
 * 用例只使用 pages.ts 的操作，被测版本由 run.mjs 的 --root 指定。
 */
import { expect, type Browser, type Page } from '@playwright/test'
import { writeFile } from 'node:fs/promises'
import path from 'node:path'
import * as pages from './pages.ts'

type Case = (page: Page, out: string) => Promise<void>

async function record(page: Page, out: string, id: string, data: object): Promise<void> {
  await page.screenshot({ path: path.join(out, id + '.png'), fullPage: true })
  await writeFile(path.join(out, id + '.json'), JSON.stringify(data, null, 2) + '\n', {
    flag: 'wx',
  })
}

async function askAsSam(page: Page, question: string): Promise<pages.TurnView> {
  await page.goto('/')
  await pages.signIn(page, 'sam')
  await expect(pages.mainNav(page)).toBeVisible()
  await pages.ask(page, question)
  return pages.readTurn(page)
}

const inventory: Case = async (page, out) => {
  const first = await askAsSam(page, '上周各品类验收压仓量')
  const options = first.clarification?.options.filter((o) => o.includes('期末库存')) ?? []
  expect(options).toHaveLength(1)
  const label = options[0] ?? ''
  const tables = await page.getByRole('table', { name: '查询结果' }).count()
  expect(tables).toBe(0)
  await record(page, out, 'offered', { label, tables })
  await pages.choose(page, label)
  const next = await pages.readTurn(page, 1)
  const repeat = next.clarification !== undefined
  const seen = {
    repeat,
    reason: next.clarification?.question ?? '',
    columns: next.answer?.columns ?? [],
    fields: next.answer?.understood ?? [],
    rows: next.answer?.rowCount ?? 0,
  }
  await record(page, out, 'choice', seen)
  expect(repeat).toBe(false)
  expect(label).toBe('上周各品类的期末库存')
  expect(seen.rows).toBe(3)
  expect(seen.columns).toContain('品类')
  expect(seen.columns.join()).toContain('期末库存')
  expect(seen.fields.join()).toContain('按品类拆分')
  expect(seen.fields.join()).toContain('上周')
}

const comparison: Case = async (page, out) => {
  const view = await askAsSam(page, '上周GMV下降的省份')
  expect(view.clarification?.question).toContain('要和哪一期比较')
  await record(page, out, 'comparison', { options: view.clarification?.options })
}

const gateway =
  (user: string, role: string): Case =>
  async (page, out) => {
    await page.goto('/')
    const origin = new URL(page.url()).origin
    const login = await page.request.post('/api/v1/auth/login', {
      headers: { 'X-Requested-With': 'fetch' },
      data: { username: user, password: pages.E2E_PASSWORD },
    })
    expect(login.ok()).toBe(true)
    const { token } = (await login.json()) as { token: string }
    const headers = { authorization: 'Bearer ' + token }
    const me = await page.request.get('/api/v1/auth/me', { headers })
    expect(me.ok()).toBe(true)
    const { roles } = (await me.json()) as { roles: string[] }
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
    await pages.mainNav(page).getByRole('button', { name: '企业', exact: true }).click()
    const nav = pages.orgNav(page)
    await expect(nav.getByRole('button', { name: '指标目录' })).toBeVisible()
    const entry = nav.getByRole('button', { name: '运行诊断' })
    expect(await page.evaluate(() => sessionStorage.getItem('bi.token'))).toBeNull()
    const visible = await entry.isVisible()
    if (visible && admin) {
      await entry.click()
      for (const name of ['提交趋势', '处理与交付'])
        await expect(page.getByRole('region', { name })).toBeVisible()
    }
    await record(page, out, role, {
      admin,
      visible,
      api: api.status(),
      overview: visible && admin,
    })
    expect(visible).toBe(admin)
    expect(api.status()).toBe(admin ? 200 : 403)
  }

export const PROBES: Record<'choice' | 'roles', Case[]> = {
  choice: [inventory, comparison],
  roles: [gateway('ada', 'admin'), gateway('alice', 'analyst')],
}

/** 逐个执行用例，每例使用独立的浏览器环境。返回失败数，失败原因写到标准错误。 */
export async function runProbes(
  browser: Browser,
  baseURL: string,
  suite: 'choice' | 'roles',
  out: string,
): Promise<{ cases: number; failed: number }> {
  let failed = 0
  for (const probe of PROBES[suite]) {
    const context = await browser.newContext({ baseURL, locale: 'zh-CN' })
    try {
      const page = await context.newPage()
      page.setDefaultTimeout(30_000)
      await probe(page, out)
    } catch (e) {
      failed += 1
      console.error(e instanceof Error ? e.message : e)
    } finally {
      await context.close()
    }
  }
  return { cases: PROBES[suite].length, failed }
}
