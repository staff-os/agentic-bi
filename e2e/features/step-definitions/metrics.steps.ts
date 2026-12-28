import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab, useTheme } from './session.steps.ts'

const DATA_TIMEOUT = 20_000

const editor = (w: BiWorld): Locator => w.page.getByRole('region', { name: /^修改口径/ })

const definition = (w: BiWorld): Locator =>
  w.page.getByRole('tabpanel').locator('.definition-text').first()

const catalog = (w: BiWorld) => w.page.getByRole('table', { name: '指标', exact: true })
const preview = (w: BiWorld) => w.page.getByRole('region', { name: '指标预览' })

export async function openMetricPreview(w: BiWorld, name: string) {
  await catalog(w).getByRole('button', { name, exact: true }).click()
  await expect(preview(w)).toContainText(name)
  await preview(w).getByRole('button', { name: '完整详情' }).click()
  await expect(w.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
}

When('I open the metric {string}', async function (this: BiWorld, name: string) {
  await this.page.getByLabel('搜索指标').fill(name)
  await openMetricPreview(this, name)
})

async function newComposite(w: BiWorld) {
  await w.page.getByRole('button', { name: '新建指标', exact: true }).click()
  await w.page.getByRole('menuitem', { name: '新建复合指标' }).click()
  const dialog = w.page.getByRole('dialog', { name: '新建复合指标' })
  await expect(dialog).toBeVisible()
  return dialog
}

When('I open the metric tab {string}', async function (this: BiWorld, tab: string) {
  await this.page
    .getByRole('tablist', { name: '指标详情' })
    .getByRole('tab', { name: new RegExp(`^${tab}`) })
    .click()
})

Then('the metric definition should read {string}', async function (this: BiWorld, text: string) {
  await expect(definition(this)).toContainText(text, { timeout: DATA_TIMEOUT })
})

Then(
  'the metric definition should not read {string}',
  async function (this: BiWorld, text: string) {
    await expect(definition(this)).toBeVisible()
    await expect(definition(this)).not.toContainText(text, { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the version {string} should be {string}',
  async function (this: BiWorld, version: string, status: string) {
    const row = this.page
      .getByRole('table', { name: '版本' })
      .getByRole('row')
      .filter({ has: this.page.getByRole('cell', { name: version, exact: true }) })
    await expect(row).toContainText(status)
  },
)

Then('I should not be offered to change the caliber', async function (this: BiWorld) {
  await expect(this.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '修改口径' })).toHaveCount(0)
})

When('I start changing the caliber', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '修改口径' }).click()
  await expect(editor(this)).toBeVisible()
})

When(
  'I add the filter {string} {string} {string}',
  async function (this: BiWorld, field: string, op: string, value: string) {
    await editor(this).getByRole('button', { name: '+ 添加条件' }).click()
    const row = editor(this)
      .getByRole('group', { name: /^过滤条件 / })
      .last()
    await row.getByRole('combobox', { name: '过滤字段' }).selectOption({ label: field })
    await row.getByRole('combobox', { name: '比较方式' }).selectOption({ label: op })
    await row.getByLabel('取值').fill(value)
  },
)

When('I give the reason {string}', async function (this: BiWorld, reason: string) {
  await editor(this).getByLabel('变更原因（必填）').fill(reason)
})

When('I run the test comparison', async function (this: BiWorld) {
  await editor(this).getByRole('button', { name: '试算对比' }).click()
})

Then('I should see the test comparison by week', async function (this: BiWorld) {
  const table = this.page.getByRole('table', { name: '试算对比' })
  await expect(table).toBeVisible({ timeout: DATA_TIMEOUT })
  // Eight weeks plus the header row.
  await expect(table.getByRole('row')).toHaveCount(9)
})

When('I submit the change for review', async function (this: BiWorld) {
  await editor(this).getByRole('button', { name: '提交评审' }).click()
  await expect(this.page.getByRole('status').filter({ hasText: '评审' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

Then('I should not be offered to approve the change', async function (this: BiWorld) {
  await expect(this.page.getByRole('tablist', { name: '指标详情' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '批准并生效' })).toHaveCount(0)
})

When('I review {string} v{int}', async function (this: BiWorld, metric: string, version: number) {
  await this.page.getByRole('button', { name: `评审「${metric}」v${version}` }).click()
  await expect(
    this.page.getByRole('region', { name: new RegExp(`v${version} 待评审`) }),
  ).toBeVisible()
})

When('I approve the change', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '批准并生效' }).click()
  await expect(this.page.getByRole('status').filter({ hasText: '已批准' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

When(
  'I reject the change with the comment {string}',
  async function (this: BiWorld, comment: string) {
    await this.page.getByLabel('评审意见（驳回时必填）').fill(comment)
    await this.page.getByRole('button', { name: '驳回' }).click()
    await expect(this.page.getByRole('status').filter({ hasText: '已驳回' })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
  },
)

When(
  'I roll the metric back with the reason {string}',
  async function (this: BiWorld, reason: string) {
    await this.page.getByRole('button', { name: /^回滚到 v/ }).click()
    const box = this.page.getByRole('dialog', { name: '回滚口径' })
    await expect(box).toContainText(/v\d+ → v\d+/)
    const field = box.getByLabel('回滚原因（必填）')
    const confirm = box.getByRole('button', { name: '确认回滚' })
    await field.fill('   ')
    await expect(confirm).toBeDisabled()
    await field.fill(reason)
    await box.screenshot({ path: 'cucumber-report/rollback.png' })
    await confirm.click()
  },
)

When(
  'I create the composite metric {string} with key {string} as {string} because {string}',
  async function (this: BiWorld, name: string, key: string, expr: string, reason: string) {
    const dialog = await newComposite(this)
    await dialog.getByLabel('名称').fill(name)
    await dialog.getByLabel('标识').fill(key)
    await dialog.getByLabel('表达式').fill(expr)
    await dialog.getByLabel('新建原因（提交时必填）').fill(reason)
    await dialog.getByRole('button', { name: '提交评审' }).click()
    await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the metric {string} should await review as a new metric',
  async function (this: BiWorld, name: string) {
    const heading = this.page.getByRole('heading', { level: 2 }).filter({ hasText: name })
    await expect(heading).toContainText('待评审（新指标）', { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the answer should be computed from {string}',
  async function (this: BiWorld, caliber: string) {
    const answer = this.page.getByRole('region', { name: '回答' }).last()
    await expect(answer.locator('.lineage')).toContainText(caliber)
  },
)

When('I start creating a composite metric', async function (this: BiWorld) {
  await newComposite(this)
})

When('I switch the metric catalog to the compact table', async function (this: BiWorld) {
  await expect(preview(this)).toContainText('适用日期')
  await this.page.getByRole('button', { name: '紧凑表格' }).click()
  await expect(catalog(this).getByRole('columnheader', { name: '口径摘要' })).toBeVisible()
})

Then('I can preview a metric in the default split catalog', async function (this: BiWorld) {
  const page = this.page
  await page.setViewportSize({ width: 1440, height: 900 })
  await expect(page.getByRole('button', { name: '分栏查阅' })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  const grid = catalog(this)
  await grid.getByRole('button', { name: '支付转化率', exact: true }).click()
  await expect(preview(this)).toContainText('pay_cvr')
  await expect(preview(this)).toContainText('支付用户数')
  await expect(preview(this)).toContainText('访问用户数')
  await expect(preview(this)).toContainText('是否测试账号')
  await page.screenshot({ path: 'cucumber-report/catalog-split.png' })
  await preview(this)
    .getByRole('button', { name: /版本记录/ })
    .click()
  // 治理场景回滚后，最新创建的 v3 仍在历史中，当前口径应为 v2。
  const current = preview(this).locator('li[aria-current="true"]')
  await expect(current).toHaveCount(1)
  await expect(current.locator('strong')).toHaveText('v2')
  await expect(current).toContainText('当前')
  await expect(preview(this).getByRole('listitem').last()).toContainText('v1')
})

Then('I can switch to the compact catalog without losing filters', async function (this: BiWorld) {
  const page = this.page
  const grid = catalog(this)
  const search = page.getByLabel('搜索指标')
  const domain = page.getByRole('combobox', { name: '域', exact: true })
  const compact = page.getByRole('button', { name: '紧凑表格' })
  await domain.selectOption('trade')
  await search.fill('GMV')
  await expect(preview(this)).toContainText('GMV')
  await compact.click()
  await expect(compact).toHaveAttribute('aria-pressed', 'true')
  await expect(preview(this)).toBeHidden()
  await expect(search).toHaveValue('GMV')
  await expect(domain).toHaveValue('trade')
  await grid.getByRole('button', { name: 'GMV', exact: true }).click()
  await expect(definition(this)).toContainText('是否测试账号')
  await page.getByRole('button', { name: '← 指标目录' }).click()
  await expect(compact).toHaveAttribute('aria-pressed', 'true')
  await expect(search).toHaveValue('GMV')
  await expect(domain).toHaveValue('trade')
  await search.clear()
  await domain.selectOption('')
  await expect(grid.getByRole('button', { name: '订单数', exact: true })).toBeVisible()
  await page.screenshot({ path: 'cucumber-report/catalog-compact.png' })
  await page.getByRole('button', { name: '分栏查阅' }).click()
  await expect(preview(this)).toContainText('GMV')
})

Then('I can inspect dimensions and preview a metric on a phone', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '维度目录' }).click()
  const dimensions = page.getByRole('dialog', { name: '维度目录' })
  await expect(dimensions).toContainText('大区')
  await dimensions.getByRole('button', { name: '关闭弹窗' }).click()
  await expect(dimensions).toBeHidden()
  await useTheme(page, 'dark')
  await page.screenshot({ path: 'cucumber-report/catalog-dark.png', animations: 'disabled' })
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(preview(this)).toBeHidden()
  const list = page.locator('.catalog')
  expect(await list.evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(true)
  await page.screenshot({ path: 'cucumber-report/catalog-narrow.png' })
  await catalog(this).getByRole('button', { name: '订单数', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '指标预览' })
  await expect(dialog).toContainText('order_cnt')
  await expect(dialog).toContainText('是否测试账号')
  await page.screenshot({
    path: 'cucumber-report/catalog-narrow-preview.png',
    animations: 'disabled',
  })
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(catalog(this)).toBeVisible()
})

When(
  'I browse a simulated catalog of {int} metrics',
  async function (this: BiWorld, count: number) {
    const page = this.page
    await page.setViewportSize({ width: 1366, height: 768 })
    await page.route('**/api/v1/metrics', async (route) => {
      const response = await route.fetch()
      const entries = (await response.json()) as Record<string, unknown>[]
      const rows = Array.from({ length: count }, (_, i) => ({
        ...entries[0],
        key: 'sample_' + i,
        name: '测试指标 ' + i,
        synonyms: ['别名' + i],
        currentCaliber: 'sample_' + i + '@v1',
        pending: null,
      }))
      await route.fulfill({ response, json: rows })
    })
    await page.route('**/api/v1/metrics/sample_*', async (route) => {
      const key = route.request().url().split('/').pop()
      await route.fulfill({ json: { key, versions: [], current: null, editor: null } })
    })
    await openTab(this, '指标目录')
  },
)

Then(
  'I can page through metrics and keep the selection across layouts',
  async function (this: BiWorld) {
    const page = this.page
    const grid = catalog(this)
    const rows = grid.locator('tbody tr')
    const pager = page.locator('.bi-metric-pager')
    await expect(pager).toContainText('144 项')
    const count = await rows.count()
    expect(count).toBeGreaterThan(2)
    expect(count).toBeLessThan(20)
    await rows.nth(1).getByRole('button').click()
    await page.keyboard.press('Tab')
    await expect(rows.nth(2).getByRole('button')).toBeFocused()
    await page.keyboard.press('ArrowUp')
    await expect(rows.nth(1).getByRole('button')).toBeFocused()
    await page.keyboard.press('ArrowUp')
    await expect(rows.first().getByRole('button')).toBeFocused()
    await expect(preview(this)).toContainText('sample_0')
    await rows.last().getByRole('button').press('ArrowDown')
    await expect(preview(this)).toContainText('sample_' + count)
    await expect(rows.first().getByRole('button')).toBeFocused()
    await page.getByRole('button', { name: '紧凑表格' }).click()
    await page.getByLabel('每页条数').selectOption('50')
    await expect(rows).toHaveCount(50)
    await expect(
      grid.getByRole('button', { name: '测试指标 ' + count, exact: true }),
    ).toHaveAttribute('aria-current', 'true')
    const search = page.getByLabel('搜索指标')
    await search.fill('测试指标')
    await rows.last().scrollIntoViewIfNeeded()
    const scroller = page.locator('.bi-metric-scroll')
    expect(await scroller.evaluate((e) => e.scrollTop)).toBeGreaterThan(0)
    await search.fill('测试指标 1')
    await expect(pager).toContainText('1–50 / 55')
    expect(await scroller.evaluate((e) => e.scrollTop)).toBe(0)
    await search.clear()
    await expect(pager).toContainText('1–50 / 144')
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(pager).toContainText('51–100 / 144')
    await page.getByRole('button', { name: '下一页' }).click()
    await expect(rows).toHaveCount(44)
    await expect(page.getByRole('button', { name: '下一页' })).toBeDisabled()
    expect(
      await page.locator('.mine-main').evaluate((e) => e.scrollHeight <= e.clientHeight + 1),
    ).toBe(true)
    await page.getByLabel('搜索指标').fill('别名143')
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('测试指标 143')
    await page.getByRole('button', { name: '分栏查阅' }).click()
    await expect(preview(this)).toContainText('sample_143')
  },
)
