import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

const errors = new WeakMap<BiWorld, string[]>()
function watch(w: BiWorld) {
  const issues = errors.get(w) ?? []
  errors.set(w, issues)
  w.page.on('pageerror', (e) => issues.push(e.message))
  w.page.on('console', (m) => {
    if (m.type() === 'error') issues.push(m.text())
  })
}
const panel = (w: BiWorld) => w.page.getByRole('region', { name: '业务概念', exact: true })

When(
  'I correct the business phrase {string} to stock with consent',
  async function (this: BiWorld, term: string) {
    const { page } = this
    watch(this)
    await page.getByRole('button', { name: '纠正业务词', exact: true }).last().click()
    const dialog = page.getByRole('dialog', { name: '纠正业务词' })
    await dialog.getByLabel('原问中的业务短语').fill(term)
    await dialog.getByLabel('实际想看的指标').selectOption('stock_qty')
    const send = dialog.getByRole('button', { name: '提交纠正' })
    await expect(send).toBeDisabled()
    await dialog.getByRole('checkbox', { name: /确认短语/ }).check()
    expect(await dialog.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await dialog.screenshot({ path: 'cucumber-report/learn-correction.png' })
    await send.click()
    await expect(page.getByText('已记录词义纠正', { exact: true })).toBeVisible()
  },
)
Then('I should see a clarification without the learned hint', async function (this: BiWorld) {
  const c = this.page.getByRole('region', { name: '需要澄清' }).last()
  await expect(c).toBeVisible()
  await expect(c).not.toContainText('按期末库存的当前口径')
})
When(
  'I accept the generated suggestion for {string}',
  async function (this: BiWorld, term: string) {
    const p = panel(this)
    await p.getByRole('button', { name: '知识缺口', exact: true }).click()
    const gap = p.getByRole('article', { name: term, exact: true })
    await expect(gap).toContainText('期末库存')
    await expect(gap).toContainText('澄清 2')
    await expect(gap).toContainText('纠正 1')
    await expect(gap).toContainText('反例')
    await gap.screenshot({ path: 'cucumber-report/learn-candidate.png' })
    await gap.getByRole('button', { name: '采纳为草稿' }).click()
    const dialog = this.page.getByRole('dialog')
    await expect(dialog).toContainText('用户授权纠正')
    await dialog.getByRole('button', { name: '回放并送审' }).click()
    await expect(dialog).toContainText('回放通过')
    expect(errors.get(this)).toEqual([])
  },
)
When('I approve the learned stock term {string}', async function (this: BiWorld, term: string) {
  watch(this)
  const { page } = this
  await page.setViewportSize({ width: 1440, height: 960 })
  await useTheme(page, 'dark')
  const p = panel(this)
  await p.getByRole('button', { name: '知识缺口', exact: true }).click()
  const gap = p.getByRole('article', { name: term, exact: true })
  await gap.getByRole('button', { name: '查看关联提案' }).click()
  const d = page.getByRole('dialog')
  await expect(d).toContainText('回放通过')
  await expect(d).toContainText('退化 0')
  expect(await d.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await d.screenshot({ path: 'cucumber-report/learn-review.png' })
  await d.getByRole('button', { name: '批准并发布' }).click()
  await expect(p.getByRole('article', { name: term, exact: true })).toContainText('期末库存')
  await p.getByRole('button', { name: '知识缺口', exact: true }).click()
  await expect(p.getByRole('button', { name: '刷新缺口' })).toBeVisible()
  await expect(p.getByText('正在汇总信号…')).toHaveCount(0)
  await expect(p.getByRole('article', { name: term, exact: true })).toHaveCount(0)
  expect(errors.get(this)).toEqual([])
})
Then('I confirm the learned stock term', async function (this: BiWorld) {
  const c = this.page.getByRole('region', { name: '需要澄清' }).last()
  await expect(c).toContainText('按期末库存的当前口径')
  await c.getByRole('button', { name: '期末库存', exact: true }).click()
})
Then('I should not see stock units for the amount', async function (this: BiWorld) {
  const c = this.page.getByRole('region', { name: '需要澄清' }).last()
  await expect(c).toBeVisible()
  await expect(c.getByRole('button', { name: '期末库存' })).toHaveCount(0)
  await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
  expect(errors.get(this)).toEqual([])
})

When('I submit and withdraw a metric correction for the answer', async function (this: BiWorld) {
  const { page } = this
  const open = page.getByRole('button', { name: '纠正业务词', exact: true })
  await open.click()
  const dialog = page.getByRole('dialog', { name: '纠正业务词' })
  await expect(dialog.getByRole('option', { name: /GMV/ })).toHaveCount(0)
  await dialog.getByLabel('原问中的业务短语').fill('销售额')
  await dialog.getByLabel('实际想看的指标').selectOption('order_cnt')
  await dialog.getByRole('checkbox', { name: /确认短语/ }).check()
  await dialog.getByRole('button', { name: '提交纠正' }).click()
  await expect(page.getByText('已记录词义纠正', { exact: true })).toBeVisible()
  await open.click()
  await dialog.getByRole('button', { name: '撤回纠正' }).click()
  await expect(page.getByText('已撤回纠正', { exact: true })).toBeVisible()
})
Then('the original result remains unchanged', async function (this: BiWorld) {
  await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(1)
  await expect(this.page.getByRole('columnheader', { name: 'GMV' }).first()).toBeVisible()
  await this.page.getByRole('button', { name: '回答有用', exact: true }).click()
  await expect(this.page.getByRole('button', { name: '回答有用', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
})
