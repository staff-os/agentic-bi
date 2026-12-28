import { Then, When } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, useTheme } from './session.steps.ts'

const grid = (page: Page) => page.getByRole('table', { name: '数据源', exact: true })
const preview = (page: Page) => page.getByRole('region', { name: '数据源预览' })
const split = (page: Page) => page.getByRole('button', { name: '分栏查阅', exact: true })
const compact = (page: Page) => page.getByRole('button', { name: '紧凑表格', exact: true })
const search = (page: Page) => page.getByLabel('搜索数据源', { exact: true })
const filter = (page: Page, name: string) => page.getByRole('combobox', { name, exact: true })
const source = (page: Page, name: string) => grid(page).getByRole('button', { name, exact: true })
const capture = (page: Page, name: string) =>
  page.screenshot({
    path: 'cucumber-report/source-catalog-' + name + '.png',
    animations: 'disabled',
  })
const replica = '目录验收副本'
const builtIn = '演示数仓'

async function choose(page: Page, name: string) {
  await search(page).fill(name)
  await source(page, name).click()
  await expect(preview(page)).toContainText(name)
}

When(
  'I inspect the warehouse metadata in the split source catalog',
  async function (this: BiWorld) {
    const { page } = this
    const writes: string[] = []
    page.on('request', (request) => {
      const path = new URL(request.url()).pathname
      if (
        path.startsWith('/api/v1/datasources/') &&
        (path.endsWith('/preview') || request.method() !== 'GET')
      )
        writes.push(path)
    })
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.getByRole('button', { name: '返回列表', exact: true }).click()
    await expect(split(page)).toHaveAttribute('aria-pressed', 'true')
    await choose(page, replica)
    await choose(page, builtIn)
    const panel = preview(page)
    await panel.getByRole('button', { name: /^表与字段/ }).click()
    await panel.getByRole('button', { name: /fct_trade_di/ }).click()
    await expect(panel).toContainText('pay_amount')
    await capture(page, 'fields')
    await panel.getByRole('button', { name: '返回表目录' }).click()
    await panel.getByRole('button', { name: '跨表搜索' }).click()
    await panel.getByRole('searchbox', { name: '搜索所有表的字段' }).fill('region_code')
    const hits = panel.getByRole('table', { name: '跨表搜索结果' })
    const hit = hits.getByRole('row').filter({ hasText: 'fct_trade_di' })
    await hit.getByRole('button', { name: '定位字段' }).click()
    await expect(panel.locator('tr.bi-ds-match')).toContainText('region_code')
    await panel.getByRole('button', { name: /^引用/ }).click()
    await expect(panel.getByRole('list', { name: '引用的数据集' })).toContainText('ds_trade')
    await panel.getByRole('button', { name: /^操作记录/ }).click()
    await expect(
      panel.getByRole('table', { name: '操作记录' }).or(panel.getByText('暂无操作记录。')),
    ).toBeVisible()
    await panel.getByRole('button', { name: '概览', exact: true }).click()
    await search(page).clear()
    await expect(grid(page).locator('tbody tr').nth(1)).toBeVisible()
    await expect(panel.getByRole('button', { name: '完整详情' })).toBeVisible()
    await page.mouse.move(0, 0)
    await capture(page, 'split')
    expect(writes).toEqual([])
  },
)

Then('I can test and sync only the selected source', async function (this: BiWorld) {
  const { page } = this
  await choose(page, replica)
  const panel = preview(page)
  for (const [action, path, text] of [
    ['测试连接', 'test', '连接成功'],
    ['同步元数据', 'sync', '同步完成'],
  ]) {
    const [response] = await Promise.all([
      page.waitForResponse(
        (r) =>
          r.request().method() === 'POST' &&
          new URL(r.url()).pathname === '/api/v1/datasources/e2e_source_catalog/' + path,
      ),
      panel.getByRole('button', { name: action, exact: true }).click(),
    ])
    expect(response.ok()).toBe(true)
    await expect(panel).toContainText(text, { timeout: 20000 })
  }
  await panel.getByRole('button', { name: /^表与字段/ }).click()
  await expect(panel.getByRole('button', { name: /fct_trade_di/ })).toBeVisible()
  await choose(page, builtIn)
  await panel.getByRole('button', { name: '概览', exact: true }).click()
  await expect(panel).not.toContainText('同步完成')
  await expect(panel).not.toContainText(replica)
  await filter(page, '类型').selectOption('H2')
  await filter(page, '引用情况').selectOption('used')
  await source(page, builtIn).click()
  await expect(source(page, builtIn)).toHaveAttribute('aria-current', 'true')
})

When('I switch to the compact source catalog', async function (this: BiWorld) {
  const { page } = this
  await compact(page).click()
  await expect(compact(page)).toHaveAttribute('aria-pressed', 'true')
  await expect(preview(page)).toBeHidden()
  await expect(grid(page).locator('tbody tr').first()).toBeVisible()
})

Then(
  'I can return to the same source and filters from its full details',
  async function (this: BiWorld) {
    const { page } = this
    const verify = async () => {
      await expect(search(page)).toHaveValue(builtIn)
      await expect(filter(page, '类型')).toHaveValue('H2')
      await expect(filter(page, '引用情况')).toHaveValue('used')
      await expect(source(page, builtIn)).toHaveAttribute('aria-current', 'true')
    }
    await verify()
    await source(page, builtIn).click()
    await expect(page.getByRole('tab', { name: '表与字段' })).toHaveAttribute(
      'aria-selected',
      'true',
    )
    await expect(page.getByRole('heading', { level: 2 })).toContainText(builtIn)
    await page.getByRole('button', { name: '返回列表', exact: true }).click()
    await expect(compact(page)).toHaveAttribute('aria-pressed', 'true')
    await verify()
    await split(page).click()
    await verify()
    await expect(preview(page)).toContainText(builtIn)
    await filter(page, '类型').selectOption('')
    await filter(page, '引用情况').selectOption('')
    await search(page).clear()
    await compact(page).click()
    await expect(grid(page).locator('tbody tr').nth(1)).toBeVisible()
    await capture(page, 'compact')
    await split(page).click()
  },
)

Then('I can read the source catalog on a phone', async function (this: BiWorld) {
  const { page } = this
  await useTheme(page, 'dark')
  await capture(page, 'dark')
  await search(page).fill(builtIn)
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(preview(page)).toBeHidden()
  await source(page, builtIn).click()
  const dialog = page.getByRole('dialog', { name: '数据源预览' })
  await expect(dialog).toContainText(builtIn)
  await capture(page, 'narrow-preview')
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await compact(page).click()
  await expect(source(page, builtIn)).toBeVisible()
  expect(
    await page.locator('.bi-source-catalog').evaluate((e) => e.scrollWidth <= e.clientWidth + 1),
  ).toBe(true)
  await capture(page, 'narrow-table')
  await page.setViewportSize({ width: 1440, height: 900 })
  await split(page).click()
})

const simulatedName = (i: number) => '目录模拟库 ' + String(i).padStart(3, '0')

When(
  'I browse a simulated catalog of {int} data sources',
  async function (this: BiWorld, count: number) {
    const { page } = this
    await page.setViewportSize({ width: 1366, height: 768 })
    const at = '2026-12-14T10:00:00Z'
    // 116 同时连接与同步失败，117 单独同步失败，118 快照失败，119 仅连接失败。
    const sources = Array.from({ length: count }, (_, i) => {
      const snapshot = i === 118
      const type = snapshot ? 'FILE' : i < 100 ? 'MYSQL' : 'POSTGRESQL'
      const status = i === 116 || i === 119 ? 'FAILED' : i === 115 ? 'UNTESTED' : 'OK'
      return {
        key: 'catalog_' + i,
        name: simulatedName(i),
        type,
        typeLabel: snapshot ? 'REST API' : type,
        connector: snapshot ? 'API' : null,
        builtIn: false,
        address: 'warehouse-' + i + '.example.invalid',
        settings: { params: {} },
        hasPassword: false,
        status,
        syncState: i === 116 || i === 117 ? 'FAILED' : 'IDLE',
        lastTest: null,
        lastSync: null,
        refresh: snapshot
          ? { everySeconds: 3600, lastAt: at, ok: false, automatic: true, failures: 2 }
          : null,
        usageCount: i % 2 === 0 ? 1 : 0,
        createdBy: 'sam',
        createdAt: at,
        updatedBy: 'sam',
        updatedAt: at,
        version: 1,
      }
    })
    await page.route(/\/api\/v1\/datasources(?:\?.*)?$/, (route) =>
      route.fulfill({ json: sources }),
    )
    await page.route('**/api/v1/datasources/catalog_*/tables*', (route) =>
      route.fulfill({ json: [] }),
    )
    await page.route('**/api/v1/datasources/catalog_*/sync-schedule', (route) =>
      route.fulfill({
        json: { enabled: false, available: true, frequency: 'DAILY', time: '07:00' },
      }),
    )
    await page.route('**/api/v1/datasources/catalog_*/sync', (route) =>
      route.fulfill({
        json: { state: 'FAILED', automatic: false, message: '模拟同步失败', affected: [] },
      }),
    )
    await openTab(this, '数据源')
  },
)

Then(
  'the source catalog retains selection across pages and layouts',
  async function (this: BiWorld) {
    const { page } = this
    const rows = grid(page).locator('tbody tr')
    await expect(page.locator('.bi-metric-pager')).toContainText('120')
    const count = await rows.count()
    expect(count).toBeGreaterThan(2)
    expect(count).toBeLessThan(20)
    const first = await rows.first().getByRole('button').innerText()
    await rows.last().getByRole('button').press('ArrowDown')
    await expect(rows.first().getByRole('button')).toBeFocused()
    const selected = await rows.first().getByRole('button').innerText()
    expect(selected).not.toBe(first)
    await expect(preview(page)).toContainText(selected)
    await compact(page).click()
    await page.getByLabel('每页条数').selectOption('50')
    await expect(rows).toHaveCount(50)
    await expect(source(page, selected)).toHaveAttribute('aria-current', 'true')
    await capture(page, 'large-table')
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(page.locator('.bi-metric-pager')).toContainText('51–100')
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(rows).toHaveCount(20)
    await expect(page.getByRole('button', { name: '下一页' })).toBeDisabled()
    expect(
      await page.locator('.mine-main').evaluate((e) => e.scrollHeight <= e.clientHeight + 1),
    ).toBe(true)
  },
)

Then(
  'I can filter connection, sync and refresh failures without double counting',
  async function (this: BiWorld) {
    const { page } = this
    const rows = grid(page).locator('tbody tr')
    const type = filter(page, '类型')
    const usage = filter(page, '引用情况')
    const status = filter(page, '状态')
    const fault = filter(page, '异常类型')
    const attention = page.getByRole('button', { name: /仅看异常/ })
    const verify = async (ids: number[]) => {
      await expect(rows).toHaveCount(ids.length)
      for (const i of ids) await expect(source(page, simulatedName(i))).toBeVisible()
    }
    await type.selectOption('POSTGRESQL')
    await expect(rows).toHaveCount(19)
    await usage.selectOption('used')
    await expect(rows).toHaveCount(9)
    await status.selectOption('FAILED')
    await verify([116])
    await type.selectOption('')
    await status.selectOption('')
    await usage.selectOption('')
    await fault.selectOption('untested')
    await verify([115])
    await fault.selectOption('')
    await attention.click()
    await expect(attention).toHaveAttribute('aria-pressed', 'true')
    await verify([116, 117, 118, 119])
    await expect(attention).toContainText('4')
    await capture(page, 'exceptions')
    await page.setViewportSize({ width: 390, height: 844 })
    const syncOnly = rows.filter({ hasText: simulatedName(117) })
    await expect(
      syncOnly.getByText('同步失败', { exact: true }).filter({ visible: true }),
    ).toBeVisible()
    await capture(page, 'narrow-exceptions')
    await page.setViewportSize({ width: 1366, height: 768 })
    await fault.selectOption('connection')
    await verify([116, 119])
    await fault.selectOption('sync')
    await verify([116, 117])
    await fault.selectOption('refresh')
    await verify([118])
    await type.selectOption('API')
    await verify([118])
    await split(page).click()
    await expect(type).toHaveValue('API')
    await expect(fault).toHaveValue('refresh')
    await verify([118])
    await expect(preview(page)).toContainText(simulatedName(118))
  },
)
