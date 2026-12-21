import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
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
