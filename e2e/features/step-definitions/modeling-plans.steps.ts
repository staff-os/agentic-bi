import { After, When, Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signedIn, send } from './dashboard.steps.ts'
import { useTheme } from './session.steps.ts'

const plans = '/api/v1/modeling/plans'
const traffic = /fct_traffic_di$/i
const inventory = /fct_inventory_di$/i
const region = /dim_region$/i
type Plan = { id: string; state: string; results: { key: string; status: string }[] }
async function open(page: Page) {
  await page.getByRole('button', { name: '更多数据集操作' }).click()
  await page.getByRole('menuitem', { name: '整库建模' }).click()
  await expect(page.getByRole('heading', { name: '整库建模' })).toBeVisible()
}
When(
  'I start a catalog-only modeling plan for traffic, inventory and region tables',
  async function (this: BiWorld) {
    const { page } = this
    await page.setViewportSize({ width: 1440, height: 950 })
    await open(page)
    await page.getByLabel('数据源', { exact: true }).selectOption('warehouse')
    const form = page.getByRole('form', { name: '分析已同步的表' })
    await form.getByLabel('业务域', { exact: true }).selectOption('trade')
    await expect(form.getByRole('radio', { name: '只读目录' })).toBeChecked()
    await form.getByRole('radio', { name: '指定表' }).check()
    for (const name of [traffic, inventory, region])
      await form.getByRole('checkbox', { name }).check()
    await expect(form.getByRole('status')).toContainText('3 张表')
    await page.screenshot({ path: 'cucumber-report/plans-setup.png', fullPage: true })
    const created = page.waitForResponse(
      (r) => r.url().endsWith(plans) && r.request().method() === 'POST',
    )
    await form.getByRole('button', { name: '开始分析' }).click()
    const response = await created
    expect(response.ok()).toBe(true)
    const request = response.request().postDataJSON() as { probe: boolean; tables: string[] }
    expect(request.probe).toBe(false)
    expect(request.tables).toHaveLength(3)
    const plan = (await response.json()) as Plan
    this.notes.set('catalog-plan', plan.id)
    await expect(page.getByRole('checkbox', { name: traffic })).toBeEnabled({ timeout: 30000 })
  },
)

Then(
  'I can reopen the modeling plan and inspect its suggestions in both themes',
  async function (this: BiWorld) {
    const { page } = this
    await page.getByRole('button', { name: '返回数据集' }).click()
    await open(page)
    const recent = page.getByRole('complementary', { name: '最近建模任务' })
    await recent
      .getByRole('button')
      .filter({ hasText: this.notes.get('catalog-plan')?.slice(-6) ?? 'missing' })
      .click()
    const review = page.getByRole('region', { name: '候选建议' })
    await expect(review.getByRole('checkbox', { name: traffic })).not.toBeChecked()
    await expect(review.getByRole('checkbox', { name: inventory })).toBeEnabled()
    await expect(review.getByRole('checkbox', { name: region })).toBeDisabled()
    const first = review.getByRole('article', { name: traffic })
    await first.getByText('建议、依据与差异').click()
    await expect(first).toContainText('事实表')
    await expect(first.getByText('判断依据', { exact: true })).toBeVisible()
    for (const theme of ['light', 'dark']) {
      if (theme === 'dark') {
        await useTheme(page, theme)
        await page.setViewportSize({ width: 390, height: 840 })
      }
      await expect(review).toBeVisible()
      expect(await review.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
      await page.screenshot({ path: 'cucumber-report/plans-' + theme + '.png', fullPage: true })
    }
    await page.setViewportSize({ width: 1440, height: 950 })
    await useTheme(page, 'light')
  },
)
Then(
  'I can create the two selected drafts and open the new editor',
  async function (this: BiWorld) {
    const { page } = this
    const review = page.getByRole('region', { name: '候选建议' })
    await review.getByRole('checkbox', { name: traffic }).check()
    await review.getByRole('checkbox', { name: inventory }).check()
    const submit = review.getByRole('button', { name: '核对并创建草稿' })
    await submit.click()
    const dialog = page.getByRole('dialog', { name: '核对创建范围' })
    await expect(dialog).toContainText('本次不创建（1）')
    await expect(dialog).toContainText(/dim_region/i)
    await page.screenshot({
      path: 'cucumber-report/plans-confirm.png',
      fullPage: true,
      animations: 'disabled',
    })
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    await expect(review.getByRole('checkbox', { name: traffic })).toBeChecked()
    await submit.click()
    await dialog.getByRole('button', { name: '确认创建 2 份草稿' }).click()
    const results = page.getByRole('region', { name: '创建结果' })
    await expect(results).toContainText('已创建 2', { timeout: 30000 })
    const links = results.getByRole('button', { name: '打开草稿' })
    await expect(links).toHaveCount(2)
    await results.getByRole('button', { name: '查看本批对账记录' }).click()
    await expect(results.getByRole('status')).toContainText('没有匹配的已冻结对账记录')
    await page.screenshot({ path: 'cucumber-report/plans-created.png', fullPage: true })
    const key = await results.locator('.mono').first().innerText()
    await links.first().click()
    await expect(page.locator('.page-head')).toContainText(key)
    await expect(page.getByRole('button', { name: '保存草稿' })).toBeDisabled()
  },
)

After({ tags: '@modeling-plans' }, async function (this: BiWorld) {
  const id = this.notes.get('catalog-plan')
  if (!id) return
  const { api, token } = await signedIn('sam')
  const headers = { Authorization: 'Bearer ' + token }
  try {
    // 只删除本场景任务实际创建、仍处于未发布状态的草稿。
    const plan = await send<Plan>(api, token, 'get', plans + '/' + encodeURIComponent(id))
    for (const result of plan.results) {
      if (result.status !== 'CREATED') continue
      const path = '/api/v1/datasets/' + encodeURIComponent(result.key)
      const view = await send<{ status: string; publishedVersion: number }>(api, token, 'get', path)
      expect(view.status).toBe('DRAFT')
      expect(view.publishedVersion).toBe(0)
      expect((await api.delete(path, { headers })).ok()).toBe(true)
    }
  } finally {
    await api.dispose()
  }
})
