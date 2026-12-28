import { Then, When } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, useTheme } from './session.steps.ts'

const grid = (page: Page) => page.getByRole('table', { name: '数据集', exact: true })
const preview = (page: Page) => page.getByRole('region', { name: '数据集预览' })
const split = (page: Page) => page.getByRole('button', { name: '分栏查阅', exact: true })
const compact = (page: Page) => page.getByRole('button', { name: '紧凑表格', exact: true })
const source = (page: Page) => page.getByRole('combobox', { name: '数据源', exact: true })
const search = (page: Page) => page.getByLabel('搜索数据集', { exact: true })
const trade = (page: Page) =>
  grid(page).getByRole('button', { name: '交易渠道日汇总', exact: true })
const capture = (page: Page, name: string) =>
  page.screenshot({
    path: 'cucumber-report/dataset-catalog-' + name + '.png',
    animations: 'disabled',
  })

When('I preview the trade dataset from the split catalog', async function (this: BiWorld) {
  const { page } = this
  await expect(split(page)).toHaveAttribute('aria-pressed', 'true')
  await search(page).fill('fct_trade_di')
  await trade(page).click()
  await expect(preview(page)).toContainText('fct_trade_di')
  await expect(preview(page)).toContainText('dim_region')
  await expect(preview(page).getByRole('button', { name: '查看模型' })).toBeVisible()
})

Then(
  'I can inspect fields and metrics without querying business rows',
  async function (this: BiWorld) {
    const { page } = this
    const queries: string[] = []
    page.on('request', (request) => {
      const path = new URL(request.url()).pathname
      if (path.startsWith('/api/v1/datasets/') && request.method() === 'POST') queries.push(path)
    })
    await page.setViewportSize({ width: 1440, height: 900 })
    await search(page).clear()
    await expect(grid(page).locator('tbody tr').nth(1)).toBeVisible()
    await trade(page).click()
    await expect(preview(page)).toContainText('dim_region')
    await page.mouse.move(0, 0)
    await expect(preview(page).getByRole('button', { name: '概览', exact: true })).toBeVisible()
    await capture(page, 'split')
    await source(page).selectOption('warehouse')
    await search(page).fill('ds_trade')
    await trade(page).click()
    const panel = preview(page)
    await panel.getByRole('button', { name: /^字段/ }).click()
    await expect(panel).toContainText('支付金额')
    await panel.getByRole('button', { name: /^指标/ }).click()
    await expect(panel).toContainText('GMV')
    await panel.getByRole('button', { name: '更新与质量' }).click()
    await expect(panel).toContainText('数据截至')
    await panel.getByRole('button', { name: '概览', exact: true }).click()
    await expect(panel).toContainText('dim_region')
    await panel.getByRole('button', { name: /dim_region/ }).click()
    await expect(panel).toContainText('f.region_code = r.region_code')
    expect(queries).toEqual([])
  },
)

When('I switch to the compact dataset catalog', async function (this: BiWorld) {
  const { page } = this
  await compact(page).click()
  await expect(compact(page)).toHaveAttribute('aria-pressed', 'true')
  await expect(preview(page)).toBeHidden()
  await expect(grid(page).getByRole('columnheader', { name: '数据截至' })).toBeVisible()
  await expect(trade(page)).toHaveAttribute('aria-current', 'true')
})

Then(
  'I can return from the dataset editor with both filters intact',
  async function (this: BiWorld) {
    const { page } = this
    await expect(source(page)).toHaveValue('warehouse')
    await expect(search(page)).toHaveValue('ds_trade')
    await trade(page).click()
    await expect(page.getByRole('tablist', { name: '数据集编辑' })).toBeVisible()
    await expect(page.getByRole('heading', { level: 2 })).toContainText('交易渠道日汇总')
    await page.getByRole('button', { name: '← 数据集', exact: true }).click()
    await expect(compact(page)).toHaveAttribute('aria-pressed', 'true')
    await expect(source(page)).toHaveValue('warehouse')
    await expect(search(page)).toHaveValue('ds_trade')
    await expect(trade(page)).toHaveAttribute('aria-current', 'true')
    await search(page).clear()
    await expect(grid(page).locator('tbody tr').nth(1)).toBeVisible()
    await capture(page, 'compact')
    await search(page).fill('ds_trade')
    await split(page).click()
    await expect(source(page)).toHaveValue('warehouse')
    await expect(search(page)).toHaveValue('ds_trade')
    await expect(preview(page)).toContainText('dim_region')
  },
)

Then('I can inspect the same dataset on a phone', async function (this: BiWorld) {
  const { page } = this
  await useTheme(page, 'dark')
  await capture(page, 'dark')
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(preview(page)).toBeHidden()
  await trade(page).click()
  const dialog = page.getByRole('dialog', { name: '数据集预览' })
  await expect(dialog).toContainText('dim_region')
  await capture(page, 'narrow-preview')
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await compact(page).click()
  await expect(trade(page)).toBeVisible()
  await capture(page, 'narrow-table')
  expect(
    await page.locator('.bi-dataset-catalog').evaluate((e) => e.scrollWidth <= e.clientWidth + 1),
  ).toBe(true)
  await split(page).click()
  await expect(trade(page)).toBeVisible()
  await page.getByRole('button', { name: '更多数据集操作' }).click()
  await page.getByRole('menuitem', { name: '财务对账' }).click()
  await expect(page.getByRole('heading', { name: '财务对账' })).toBeVisible()
})

When(
  'I browse a simulated catalog of {int} datasets',
  async function (this: BiWorld, count: number) {
    const { page } = this
    await page.setViewportSize({ width: 1366, height: 768 })
    const rows = Array.from({ length: count }, (_, i) => ({
      key: 'sample_' + i,
      name: '汇总数据集 ' + i,
      domain: 'trade',
      dataSource: i < 100 ? 'warehouse' : 'archive',
      baseTable: 'fct_sample_' + i,
      status: i === 119 ? 'FAILED' : 'PUBLISHED',
      fields: 0,
      metrics: 0,
      updatedBy: 'sam',
      updatedAt: '2026-12-14T10:00:00Z',
    }))
    await page.route('**/api/v1/datasets', (route) => route.fulfill({ json: rows }))
    await page.route('**/api/v1/datasets/options', async (route) => {
      const response = await route.fetch()
      const json = (await response.json()) as { dataSources: unknown[] }
      json.dataSources.push({ key: 'archive', name: '历史数仓', type: 'H2', builtIn: false })
      await route.fulfill({ response, json })
    })
    await page.route('**/api/v1/datasets/sample_*', async (route) => {
      const key = route.request().url().split('/').pop()
      const row = rows.find((r) => r.key === key)
      if (!row) throw new Error('未识别的数据集')
      await route.fulfill({
        json: {
          status: row.status,
          readOnly: false,
          version: 1,
          publishedVersion: 1,
          publishedAt: null,
          publishedBy: null,
          lastError: null,
          publishedMetrics: [],
          rowPolicies: {},
          draft: {
            ...row,
            base: { table: row.baseTable, alias: 'f' },
            description: '',
            grain: '日',
            freshnessSla: '',
            timeField: null,
            fields: [],
            dimensions: [],
            joins: [],
            metrics: [],
          },
        },
      })
    })
    await page.route('**/api/v1/freshness/datasets', (route) =>
      route.fulfill({
        json: [116, 117].map((i) => ({
          dataset: rows[i].key,
          name: rows[i].name,
          dataSource: 'archive',
          rule: 'T+1 06:00',
          ruleText: null,
          probeable: true,
          latest: '2026-12-12',
          expected: '2026-12-14',
          status: 'LATE',
          statusLabel: '延迟',
          note: null,
          checkedAt: null,
          changedAt: null,
          notifiedAt: null,
        })),
      }),
    )
    await page.route('**/api/v1/quality/datasets', (route) =>
      route.fulfill({
        json: [116, 118].map((i) => ({
          dataset: rows[i].key,
          failing: 2,
          outcome: 'FAIL',
          checkedAt: '2026-12-14T11:00:00Z',
        })),
      }),
    )
    await openTab(this, '数据集')
  },
)

Then(
  'I can move across dataset pages and retain my selected dataset',
  async function (this: BiWorld) {
    const { page } = this
    const rows = grid(page).locator('tbody tr')
    await expect(page.locator('.bi-metric-pager')).toContainText('120')
    const count = await rows.count()
    expect(count).toBeGreaterThan(2)
    expect(count).toBeLessThan(20)
    await rows.last().getByRole('button').press('ArrowDown')
    await expect(rows.first().getByRole('button')).toBeFocused()
    await expect(preview(page)).toContainText('fct_sample_' + count)
    await compact(page).click()
    await page.getByLabel('每页条数').selectOption('50')
    await expect(rows).toHaveCount(50)
    await expect(
      grid(page).getByRole('button', { name: '汇总数据集 ' + count, exact: true }),
    ).toHaveAttribute('aria-current', 'true')
    await capture(page, 'large-table')
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(rows.first()).toContainText('汇总数据集 50')
    expect(
      await page.locator('.mine-main').evaluate((e) => e.scrollHeight <= e.clientHeight + 1),
    ).toBe(true)
  },
)

Then(
  'I can find late, failed and low-quality datasets beyond the first page',
  async function (this: BiWorld) {
    const { page } = this
    const rows = grid(page).locator('tbody tr')
    await source(page).selectOption('archive')
    await expect(rows).toHaveCount(20)
    await expect(rows.first()).toContainText('汇总数据集 100')
    const freshness = page.getByRole('combobox', { name: '数据时效' })
    await freshness.selectOption('LATE')
    await expect(rows).toHaveCount(2)
    await freshness.selectOption('')
    const state = page.getByRole('combobox', { name: '状态', exact: true })
    await state.selectOption('FAILED')
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('汇总数据集 119')
    await state.selectOption('')
    const attention = page.getByRole('button', { name: /仅看异常/ })
    await attention.click()
    await expect(attention).toHaveAttribute('aria-pressed', 'true')
    await expect(attention).toContainText('4')
    await expect(rows).toHaveCount(4)
    for (const id of [116, 117, 118, 119]) {
      await expect(
        grid(page).getByRole('button', { name: '汇总数据集 ' + id, exact: true }),
      ).toBeVisible()
    }
    await split(page).click()
    await expect(source(page)).toHaveValue('archive')
    await expect(attention).toHaveAttribute('aria-pressed', 'true')
    await expect(rows).toHaveCount(4)
    await capture(page, 'exceptions')
    await search(page).fill('fct_sample_118')
    await expect(rows).toHaveCount(1)
    await expect(preview(page)).toContainText('fct_sample_118')
  },
)
