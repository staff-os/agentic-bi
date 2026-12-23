import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import type { BiWorld } from '../support/world.ts'

When('I set the phase two theme to {string}', async function (this: BiWorld, theme: string) {
  const toggle = this.page.getByRole('button', { name: /切换主题/ })
  if (theme === 'dark') await toggle.click()
  await expect(toggle).toHaveAccessibleName(theme === 'dark' ? /深色主题/ : /浅色主题/)

  this.notes.set('phaseErrors', '')
  this.page.on('pageerror', (e) => this.notes.set('phaseErrors', e.message))
  this.page.on('console', (m) => {
    if (m.type() === 'error') this.notes.set('phaseErrors', m.text())
  })
})
When('I move and resize a widget and create another tab', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '自由布局', exact: true }).click()
  const drag = page.getByRole('button', { name: '拖动销售额', exact: true })
  await drag.scrollIntoViewIfNeeded()
  const box = await drag.boundingBox()
  if (!box) throw new Error('拖动手柄不可见')
  await page.mouse.move(box.x + 5, box.y + 5)
  await page.mouse.down()
  await page.mouse.move(box.x + 5, box.y + 69, { steps: 5 })
  await page.mouse.up()
  await page.getByRole('button', { name: '缩放销售额' }).press('ArrowRight')
  const second = page.getByRole('group', { name: '订单量的布局' })
  await second.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByLabel('所在页签').fill('订单明细')
  await page.getByRole('button', { name: '保存组件', exact: true }).click()
  await expect(page.getByRole('button', { name: '订单明细' })).toBeVisible()
})
Then(
  'my canvas positions and tabs are restored in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    await page.getByRole('button', { name: '首页', exact: true }).click()
    const first = page.locator('section.widget').filter({ hasText: '销售额' })
    await expect(first).toHaveCSS('grid-row-start', '2')
    await expect(first).toHaveCSS('grid-column-end', 'span 4')
    await expect(first.locator('.kpi-value')).toContainText(/\d/)
    await page.screenshot({ path: 'cucumber-report/' + theme + '-canvas.png' })
    await page.getByRole('button', { name: '订单明细', exact: true }).click()
    await expect(first).toHaveCount(0)
    await expect(page.locator('section.widget')).toContainText('订单量')
    expect(this.notes.get('phaseErrors')).toBe('')
  },
)
When('I configure a fixed calculation with totals', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '新增计算字段' }).click()
  await page.getByLabel('计算字段名称').fill('大区总额')
  await page.getByLabel('计算函数').selectOption('fixed')
  await page
    .getByRole('region', { name: '分析计算字段' })
    .getByRole('checkbox', { name: '大区', exact: true })
    .check()
  await page.getByRole('button', { name: '应用字段' }).click()
  await page.getByLabel('显示合计').check()
})
Then('I can transpose subtotals in {string}', async function (this: BiWorld, theme: string) {
  const page = this.page
  const table = page.getByRole('table', { name: '交叉表' })
  await expect(table).toContainText('华东 小计')
  await expect(table).toContainText('大区总额')
  const total = await table.locator('tbody tr').last().locator('td').nth(-2).innerText()
  expect(total).toMatch(/\d/)
  await page.getByRole('button', { name: '行列转置' }).click()
  await expect(table.getByRole('columnheader', { name: /华东 小计/ }).first()).toBeVisible()
  await expect(table.locator('tbody tr').last().locator('td').nth(-2)).toHaveText(total)
  await table.scrollIntoViewIfNeeded()
  await page.screenshot({ path: 'cucumber-report/' + theme + '-pivot.png' })
  expect(this.notes.get('phaseErrors')).toBe('')
})
Then(
  'I can compare definitions and configure reviews in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    await page.getByRole('tab', { name: /版本/ }).click()
    await expect(page.getByLabel('基准版本')).toHaveValue('1')
    await page.getByLabel('对比版本').selectOption('2')
    await expect(page.getByLabel('对比版本')).toHaveValue('2')
    await page.getByRole('button', { name: '试算两个版本' }).click()
    await expect(page.getByRole('table', { name: '试算对比' }).locator('tbody tr')).toHaveCount(8)
    // 无障碍场景可能已提交 GMV 的新版本，管理操作使用独立指标。
    await page.getByRole('button', { name: '← 指标目录' }).click()
    await page
      .getByRole('table', { name: '指标', exact: true })
      .getByRole('button', { name: '期末库存', exact: true })
      .click()
    await page.getByRole('button', { name: '管理指标' }).click()
    await page.getByLabel('上线状态').selectOption('off')
    await expect(page.getByRole('dialog')).toContainText('无法继续查询')
    await page.getByRole('button', { name: '取消', exact: true }).click()
    await page.getByRole('button', { name: '修改口径' }).click()
    await page.getByText(/审批与生效时间/).click()
    await page.getByRole('button', { name: '添加审批级别' }).click()
    await page.getByRole('checkbox', { name: /ada/ }).check()
    await page.getByLabel('计划生效时间').fill('2030-01-01T08:00')
    await page.screenshot({ path: 'cucumber-report/' + theme + '-governance.png' })
    expect(this.notes.get('phaseErrors')).toBe('')
  },
)

// ------------------------------------------------------------------ 看板中的计算字段

const DATA_TIMEOUT = 20_000

const widget = (w: BiWorld, title: string): Locator =>
  w.page.getByRole('region', { name: title, exact: true })

/** 按表头读取组件表格，返回每行的列名与文本。 */
async function tableRows(w: BiWorld, title: string): Promise<Record<string, string>[]> {
  const table = widget(w, title).getByRole('table', { name: '查询结果' })
  await expect(table).toBeVisible({ timeout: DATA_TIMEOUT })
  const headers = await table.getByRole('columnheader').allInnerTexts()
  const rows = await table
    .locator('tbody tr')
    .evaluateAll((trs) =>
      trs.map((tr) => [...tr.querySelectorAll('td')].map((td) => td.textContent ?? '')),
    )
  return rows.map((cells) => Object.fromEntries(headers.map((h, i) => [h.trim(), cells[i] ?? ''])))
}

async function addCalculation(w: BiWorld, label: string, op: string, by?: string): Promise<void> {
  const zone = w.page.getByRole('region', { name: '分析计算字段' })
  await zone.getByRole('button', { name: '新增计算字段' }).click()
  await zone.getByLabel('计算字段名称').fill(label)
  await zone.getByLabel('计算函数').selectOption({ label: op })
  if (by) await zone.getByRole('checkbox', { name: by, exact: true }).check()
  await zone.getByRole('button', { name: '应用字段' }).click()
  await expect(zone.getByText(label, { exact: true })).toBeVisible()
}

When(
  'I add the calculated field {string} as {string} by {string}',
  async function (this: BiWorld, label: string, op: string, by: string) {
    await addCalculation(this, label, op, by)
  },
)

When(
  'I add the calculated field {string} as {string}',
  async function (this: BiWorld, label: string, op: string) {
    await addCalculation(this, label, op)
  },
)

When(
  'I add the analysis to the new dashboard {string} as the widget {string}',
  async function (this: BiWorld, dashboard: string, title: string) {
    await this.page.getByRole('button', { name: '添加到看板', exact: true }).click()
    const dialog = this.page.getByRole('dialog', { name: '添加到看板' })
    await expect(dialog.getByRole('note')).toContainText('以表格显示')
    await dialog.getByRole('radio', { name: '新建看板' }).check()
    await dialog.getByLabel('新看板名称').fill(dashboard)
    await dialog.getByLabel('组件标题').fill(title)
    await dialog.getByRole('button', { name: '添加', exact: true }).click()
    await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the widget {string} only lets me change its presentation',
  async function (this: BiWorld, title: string) {
    await this.page
      .getByRole('group', { name: `${title}的布局` })
      .getByRole('button', { name: '编辑', exact: true })
      .click()
    const dialog = this.page.getByRole('dialog', { name: '编辑组件' })
    await expect(dialog.getByRole('group', { name: '来自分析的计算字段' })).toContainText(
      'GMV · 组内占比 · 大区',
    )
    await expect(dialog.getByRole('radio')).toHaveCount(0)
    await expect(dialog.getByLabel('添加指标')).toHaveCount(0)
    await expect(dialog.getByRole('checkbox', { name: '点击联动其他组件' })).toBeVisible()
    await expect(dialog.getByRole('region', { name: '预览' }).getByRole('table')).toContainText(
      '大区内占比',
      { timeout: DATA_TIMEOUT },
    )
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    await expect(dialog).toBeHidden()
  },
)

Then(
  'the shares {string} in the widget {string} add up to 100% in each of {string}',
  async function (this: BiWorld, label: string, title: string, areas: string) {
    const expected = areas.split('、').sort()
    await expect(async () => {
      const totals = new Map<string, number>()
      for (const row of await tableRows(this, title)) {
        const area = row['大区'] ?? ''
        totals.set(area, (totals.get(area) ?? 0) + Number.parseFloat(row[label] ?? ''))
      }
      expect([...totals.keys()].sort()).toEqual(expected)
      for (const total of totals.values()) expect(Math.abs(total - 100)).toBeLessThan(0.05)
    }).toPass({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'every {string} in the widget {string} should be {string}',
  async function (this: BiWorld, label: string, title: string, value: string) {
    await expect(async () => {
      const values = (await tableRows(this, title)).map((row) => row[label])
      expect(values.length).toBeGreaterThan(0)
      expect(new Set(values)).toEqual(new Set([value]))
    }).toPass({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the widget {string} should explain {string}',
  async function (this: BiWorld, title: string, text: string) {
    await expect(widget(this, title).getByRole('note')).toHaveText(text, { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the widget {string} should have the column {string} but not {string}',
  async function (this: BiWorld, title: string, shown: string, hidden: string) {
    const headers = widget(this, title).getByRole('columnheader')
    await expect(headers.filter({ hasText: shown })).toHaveCount(1)
    await expect(headers.filter({ hasText: hidden })).toHaveCount(0)
  },
)

const ranked = async (w: BiWorld, title: string): Promise<string> =>
  JSON.stringify((await tableRows(w, title)).map((r) => [r['GMV'], r['大区内占比'], r['总排名']]))

Then(
  'I note the ranked rows of the widget {string}',
  async function (this: BiWorld, title: string) {
    this.notes.set('rankedRows', await ranked(this, title))
  },
)

Then(
  'the ranked rows of the widget {string} should differ from the noted ones',
  async function (this: BiWorld, title: string) {
    expect(await ranked(this, title)).not.toBe(this.notes.get('rankedRows'))
  },
)

// ------------------------------------------------------------------ 画成图的计算字段

const drawing = (scope: Locator, name: string): Locator =>
  scope.getByRole('img', { name: `图表：${name}`, exact: true })

Then('the analysis chart should draw {string}', async function (this: BiWorld, name: string) {
  const region = this.page.getByRole('region', { name: '分析结果' })
  await expect(drawing(region, name)).toBeVisible({ timeout: DATA_TIMEOUT })
})

When(
  'I add the calculated chart to the new dashboard {string} as the widget {string}',
  async function (this: BiWorld, dashboard: string, title: string) {
    await addWithoutNote(this, dashboard, title)
  },
)

Then(
  'the widget {string} should draw {string}',
  async function (this: BiWorld, title: string, name: string) {
    await expect(drawing(widget(this, title), name)).toBeVisible({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the bars of the widget {string} should be numbered from the top',
  async function (this: BiWorld, title: string) {
    const labels = drawing(widget(this, title), 'gmv').locator('svg text')
    await expect(async () => {
      const ranks = (await labels.allTextContents())
        .map((t) => /^(\d+)\. /.exec(t)?.[1])
        .filter((r) => r !== undefined)
        .map(Number)
      expect(ranks.length).toBeGreaterThan(2)
      expect(ranks).toEqual(ranks.map((_, i) => i + 1))
    }).toPass({ timeout: DATA_TIMEOUT })
    // 等条形展开后再截图。
    const bars = drawing(widget(this, title), 'gmv').locator('svg path')
    await expect
      .poll(async () =>
        Math.max(
          ...(await bars.evaluateAll((ps) => ps.map((p) => p.getBoundingClientRect().width))),
        ),
      )
      .toBeGreaterThan(250)
    await widget(this, title).screenshot({ path: 'cucumber-report/ranked-bars.png' })
  },
)

// ------------------------------------------------------------------ 看板中的交叉表

const crosstab = (w: BiWorld, title: string): Locator =>
  widget(w, title).getByRole('table', { name: '交叉表' })

When('I ask the analysis for totals', async function (this: BiWorld) {
  await this.page.getByLabel('显示合计').check()
})

When(
  'I add the crosstab to the new dashboard {string} as the widget {string}',
  async function (this: BiWorld, dashboard: string, title: string) {
    await addWithoutNote(this, dashboard, title)
  },
)

/** 图表类型原样保留时，对话框中没有换用其他图表的说明。 */
async function addWithoutNote(w: BiWorld, dashboard: string, title: string): Promise<void> {
  await w.page.getByRole('button', { name: '添加到看板', exact: true }).click()
  const dialog = w.page.getByRole('dialog', { name: '添加到看板' })
  await expect(dialog.getByRole('note')).toHaveCount(0)
  await dialog.getByRole('radio', { name: '新建看板' }).check()
  await dialog.getByLabel('新看板名称').fill(dashboard)
  await dialog.getByLabel('组件标题').fill(title)
  await dialog.getByRole('button', { name: '添加', exact: true }).click()
  await expect(dialog).toBeHidden({ timeout: DATA_TIMEOUT })
}

Then(
  'the crosstab {string} should have the lines {string}',
  async function (this: BiWorld, title: string, lines: string) {
    const totals = crosstab(this, title).getByRole('rowheader', { name: /小计$|^合计$/ })
    await expect(async () => {
      expect((await totals.allInnerTexts()).sort()).toEqual(lines.split('、').sort())
    }).toPass({ timeout: DATA_TIMEOUT })
  },
)

Then(
  'the crosstab {string} should only have the columns {string}',
  async function (this: BiWorld, title: string, columns: string) {
    await expect(crosstab(this, title).getByRole('columnheader')).toHaveText(
      ['大区 / 省份', ...columns.split('、').map((c) => `${c} · GMV`)],
      { timeout: DATA_TIMEOUT },
    )
  },
)

Then(
  'the subtotal and the total of the crosstab {string} are the same',
  async function (this: BiWorld, title: string) {
    const rows = crosstab(this, title).locator('tbody tr')
    const cells = (at: number) => rows.nth(at).locator('td').allInnerTexts()
    expect(await cells(-1)).toEqual(await cells(-2))
    expect((await cells(-1)).at(-1)).toMatch(/\d/)
  },
)

Then(
  'the CSV of the crosstab {string} matches what is shown',
  async function (this: BiWorld, title: string) {
    const table = crosstab(this, title)
    const headers = await table.getByRole('columnheader').allInnerTexts()
    const labels = await table.getByRole('rowheader').allInnerTexts()
    await widget(this, title)
      .getByRole('button', { name: `${title}的更多操作` })
      .click()
    const download = this.page.waitForEvent('download')
    await this.page.getByRole('menuitem', { name: '导出 CSV' }).click()
    const csv = await readFile(await (await download).path(), 'utf8')
    const lines = csv
      .trim()
      .split('\n')
      .map((l) => l.split(','))
    expect(lines[0]).toEqual(headers)
    expect(lines.slice(1).map((l) => l[0])).toEqual(labels)
  },
)
