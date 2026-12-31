import { When, Then } from '@cucumber/cucumber'
import { expect, type Page, type Locator } from '@playwright/test'
import { writeFile } from 'node:fs/promises'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

const problems = new WeakMap<BiWorld, string[]>()
When('I review the modeling advice in {string}', async function (this: BiWorld, theme: string) {
  const { page } = this
  const issues: string[] = []
  problems.set(this, issues)
  page.on('pageerror', (e) => issues.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') issues.push(m.text())
  })
  await page.setViewportSize({ width: 1440, height: 1024 })
  if (theme === 'dark') await useTheme(page, theme)
  await page.getByRole('button', { name: '自动分析', exact: true }).click()
  const modal = page.getByRole('dialog', { name: '自动建模建议' })
  await expect(modal).toContainText('日汇总事实表')
  await expect(modal.getByRole('checkbox', { name: /浏览量/ })).toBeChecked()
  const safe = modal.getByRole('article', { name: 'dim_region' })
  await expect(safe).toContainText('目标键唯一')
  await expect(safe.getByRole('checkbox')).toBeChecked()
  const duplicate = modal.getByRole('article', { name: 'dim_channel_group' })
  await expect(duplicate).toContainText('目标键不唯一')
  await expect(duplicate).not.toContainText('直播')
  await expect(duplicate.getByRole('checkbox')).toBeDisabled()
  expect(await modal.evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(true)
  await modal.screenshot({ path: 'cucumber-report/modeling-' + theme + '.png' })
  await modal.getByText(/字段与业务概念/).click()
  await expect(modal.getByRole('table', { name: '字段概念' })).toContainText('受保护字段')
  await modal.getByRole('button', { name: '采用到草稿' }).click()
  await expect(modal).toBeHidden()
  await expect(page.getByRole('button', { name: '撤销本次采用' })).toBeVisible()
  await expect(page.getByRole('table', { name: '关联表' })).toContainText('dim_region')
  await expect(page.getByRole('table', { name: '关联表' })).not.toContainText('dim_channel_group')
})

Then(
  'I can undo the suggestions without changing the stored draft',
  async function (this: BiWorld) {
    const { page } = this
    await page.getByRole('button', { name: '撤销本次采用' }).click()
    await expect(page.getByRole('table', { name: '关联表' })).toHaveCount(0)
    await expect(page.getByLabel('行粒度', { exact: true })).toHaveValue('')
    await expect(page.getByRole('button', { name: '保存草稿' })).toBeDisabled()
    expect(problems.get(this)).toEqual([])
  },
)

type Run = { table: string; mode: string; ms: number; actions: string[] }
async function measure(page: Page, key: string, auto: boolean, stock: boolean): Promise<Run> {
  const column = stock ? 'stock_qty' : 'page_view'
  const unit = stock ? '件' : '次'
  const title = stock ? '期末库存件数' : '浏览量'
  const grain = stock ? '统计日期 × 地区编码 × 品类' : '统计日期 × 省份编码 × 渠道'
  const datasetTable = stock ? 'fct_inventory_di' : 'fct_traffic_di'
  const actions: string[] = []
  async function click(locator: Locator, label: string) {
    await locator.click()
    actions.push(label)
  }
  async function fill(locator: Locator, value: string, label: string) {
    await locator.fill(value)
    actions.push(label)
  }
  const start = performance.now()
  if (auto) {
    await click(page.getByRole('button', { name: '自动分析', exact: true }), '自动分析')
    const modal = page.getByRole('dialog', { name: '自动建模建议' })
    await expect(modal.getByRole('article', { name: 'dim_region' })).toContainText('可采用')
    if (!stock)
      await expect(
        modal.getByRole('article', { name: 'dim_channel_group' }).getByRole('checkbox'),
      ).toBeDisabled()
    await click(modal.getByRole('button', { name: '采用到草稿' }), '采用到草稿')
    await expect(modal).toBeHidden()
  } else {
    await fill(page.getByLabel('行粒度', { exact: true }), grain, '填写行粒度')
    await click(page.getByRole('button', { name: '添加关联表' }), '添加关联表')
    const modal = page.getByRole('dialog', { name: '添加关联表' })
    await modal.getByRole('radio', { name: /^dim_region/ }).check()
    actions.push('选择地区表')
    await expect(modal.getByLabel('维表列 1')).not.toHaveValue('')
    await click(modal.getByRole('button', { name: '确定并检查' }), '确定并检查')
    await expect(page.getByRole('table', { name: '关联表' })).toContainText(
      '键唯一 · 匹配率 100.0%',
    )
    if (stock) {
      await click(page.getByRole('tab', { name: /^字段/ }), '切换字段')
      for (const [col, title] of [
        ['stock_qty', '库存件数'],
        ['dt', '统计日期'],
        ['region_code', '地区编码'],
      ]) {
        await fill(page.getByLabel(col + ' 显示名', { exact: true }), title, '填写字段名 ' + col)
      }
    }
    await click(page.getByRole('tab', { name: /^指标/ }), '切换指标')
    await click(page.getByRole('button', { name: '新建指标' }), '新建指标')
    const form = page.getByRole('form', { name: '新建指标' })
    await fill(form.getByLabel('名称', { exact: true }), title, '指标名称')
    await fill(form.getByLabel('标识', { exact: true }), key + '_' + column, '指标标识')
    await form.getByLabel('统计字段', { exact: true }).selectOption(column)
    actions.push('选择统计字段')
    if (stock) {
      await form.getByLabel('可加性', { exact: true }).selectOption('SEMI_ADDITIVE')
      await expect(form.getByLabel('可加性', { exact: true })).toHaveValue('SEMI_ADDITIVE')
      actions.push('选择半可加')
    }
    await fill(form.getByLabel('单位', { exact: true }), unit, '单位')
    await click(form.getByRole('button', { name: '确定', exact: true }), '确定指标')
  }
  const response = page.waitForResponse(
    (r) => r.request().method() === 'PUT' && r.url().includes('/datasets/' + key + '?'),
  )
  await click(page.getByRole('button', { name: '保存草稿' }), '保存草稿')
  const saved = await response
  await expect(page.getByRole('button', { name: '保存草稿' })).toBeDisabled()
  const ms = Math.round(performance.now() - start)
  expect(saved.ok()).toBe(true)
  const result = (await saved.json()) as {
    draft: {
      grain: string
      timeField: string
      metrics: unknown[]
      joins: unknown[]
      fields: { dimension: string }[]
    }
  }
  expect(result.draft.grain).toBe(grain)
  expect(result.draft.timeField).toBe('dt')
  expect(result.draft.metrics).toHaveLength(1)
  expect(result.draft.metrics[0]).toMatchObject({
    key: key + '_' + column,
    name: title,
    unit,
    additivity: stock ? 'SEMI_ADDITIVE' : 'ADDITIVE',
    aggregation: { function: 'SUM', field: column },
  })
  expect(result.draft.joins).toHaveLength(1)
  expect(result.draft.joins[0]).toMatchObject({
    table: 'dim_region',
    type: 'LEFT',
    keys: [{ baseColumn: 'region_code', lookupColumn: 'region_code' }],
  })
  expect(result.draft.fields.map((f) => f.dimension)).toContain('area')
  return { table: datasetTable, mode: auto ? 'assisted' : 'manual', actions, ms }
}

When(
  'I compare the two modeling paths using separate drafts',
  { timeout: 120000 },
  async function (this: BiWorld) {
    const { page } = this
    const results: Run[] = []
    for (const stock of [false, true]) {
      for (const [n, auto] of [false, true, true, false, false, true, true, false].entries()) {
        const key = (stock ? 'bench_inv_' : 'bench_flow_') + n
        const name = (stock ? '计时库存' : '计时流量') + n
        await page.getByRole('button', { name: '新建数据集' }).click()
        const form = page.getByRole('form', { name: '新建数据集' })
        await form
          .getByRole('radio', { name: stock ? /^fct_inventory_di/ : /^fct_traffic_di/ })
          .check()
        await form.getByLabel('名称', { exact: true }).fill(name)
        await form.getByLabel('标识', { exact: true }).fill(key)
        await form.getByRole('button', { name: '创建并开始建模' }).click()
        await expect(page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
        await expect(page.getByRole('button', { name: '自动分析', exact: true })).toBeEnabled()
        results.push(await measure(page, key, auto, stock))
        await page.getByRole('button', { name: '← 数据集', exact: true }).click()
      }
      await writeFile('cucumber-report/modeling-cost.json', JSON.stringify(results, null, 2))
    }
    expect(
      results
        .filter((r) => r.mode === 'assisted')
        .every((r) => r.actions.length < results[0].actions.length),
    ).toBe(true)
  },
)

When('I save and close the proposed model', async function (this: BiWorld) {
  const save = this.page.getByRole('button', { name: '保存草稿' })
  await save.click()
  await expect(save).toBeDisabled()
  await expect(this.page.getByText(/草稿已保存/)).toBeVisible()
  await this.page.getByRole('button', { name: '← 数据集', exact: true }).click()
})
Then(
  'the automatic relationship still requires a publishing check',
  async function (this: BiWorld) {
    const joins = this.page.getByRole('table', { name: '关联表' })
    await expect(joins).toContainText('自动建议 · 发布前复核')
    await expect(joins).toContainText('dim_region')
    await expect(this.page.getByLabel('行粒度', { exact: true })).toHaveValue(
      '统计日期 × 省份编码 × 渠道',
    )
  },
)

When(
  'I approve a full relationship audit in {string}',
  async function (this: BiWorld, theme: string) {
    const { page } = this
    const scans: string[] = []
    page.on('request', (request) => {
      if (request.url().includes('full=true')) scans.push(request.url())
    })
    await page.getByRole('button', { name: '发布', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '发布数据集' })
    await expect(dialog.getByRole('button', { name: '全量核验自动关联' })).toBeVisible()
    expect(scans).toHaveLength(0)
    await dialog.getByRole('button', { name: '全量核验自动关联' }).click()
    const result = dialog.getByRole('list', { name: '全量关联核验结果' })
    await expect(result).toContainText('关联前后行数 3360 → 3360')
    await expect(result).toContainText('未匹配 0 行')
    await expect(result).toContainText('多次匹配 0 行')
    expect(scans).toHaveLength(1)
    if (theme === 'dark') await page.setViewportSize({ width: 390, height: 844 })
    await expect(result).toBeVisible()
    expect(await result.evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(true)
    await result.screenshot({ path: 'cucumber-report/relations-' + theme + '.png' })
    await dialog.getByRole('button', { name: '确认发布' }).click()
    await expect(dialog).toContainText('发布成功')
    expect(scans).toHaveLength(2)
    expect(scans[1]).toContain('/publish?')
  },
)

Then(
  'the published relationship can be checked again without republishing',
  async function (this: BiWorld) {
    const { page } = this
    await page
      .getByRole('dialog', { name: '发布数据集' })
      .getByRole('button', { name: '完成' })
      .click()
    await page.getByText('复验已发布关联', { exact: true }).click()
    const results = page.getByRole('list', { name: '全量关联核验结果' })
    await expect(results).toHaveCount(0)
    await page.getByRole('button', { name: '全量复验已发布关联' }).click()
    await expect(results).toContainText('关联前后行数 3360 → 3360')
    await expect(page.getByText(/已发布第 1 版/).first()).toBeVisible()
    expect(problems.get(this)).toEqual([])
  },
)
