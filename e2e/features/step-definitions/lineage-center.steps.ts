import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab } from './session.steps.ts'
import { signedIn, send, openBoardMenu } from './dashboard.steps.ts'

Then('I can simulate the saved field change without publishing it', async function (this: BiWorld) {
  const { page } = this
  await page.getByLabel('engaged 显示名', { exact: true }).fill('有效访客人数')
  await page.getByRole('button', { name: '保存草稿' }).click()
  await expect(page.getByRole('status').filter({ hasText: '草稿已保存' })).toBeVisible()
  await openTab(this, '数据血缘')
  await page.getByLabel('搜索血缘资产').fill('流量计算')
  await page
    .getByRole('region', { name: '血缘资产目录' })
    .getByRole('button', { name: /流量计算/ })
    .click()
  await page.getByRole('button', { name: '模拟发布草稿' }).click()
  const panel = page.getByRole('region', { name: '影响范围', exact: true })
  await expect(panel).toContainText('有效访客总数')
  await panel.getByRole('button', { name: '试编译本页' }).click()
  await expect(panel).toContainText('试编译通过')
  const { api, token } = await signedIn('sam')
  try {
    const data = await send<{ status: string; publishedVersion: number }>(
      api,
      token,
      'get',
      '/api/v1/datasets/e2e_calc',
    )
    expect(data.status).toBe('CHANGED')
    expect(data.publishedVersion).toBe(1)
  } finally {
    await api.dispose()
  }
})

Then(
  'I inspect the dashboard lineage of {string} containing {string}',
  async function (this: BiWorld, board: string, expected: string) {
    const page = this.page
    const menu = await openBoardMenu(this, '更多看板操作')
    await menu.getByRole('menuitem', { name: '看板血缘' }).click()
    const dialog = page.getByRole('dialog', { name: `数据血缘 · ${board}` })
    await expect(dialog.getByRole('region', { name: '依赖关系图' })).toContainText(expected)
    await page.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
  },
)

Then(
  'I inspect lineage {string} containing {string}',
  async function (this: BiWorld, button: string, expected: string) {
    const page = this.page
    await page.getByRole('button', { name: button, exact: true }).click()
    const dialog = page.getByRole('dialog', { name: /数据血缘/ })
    await expect(dialog.getByRole('region', { name: '依赖关系图' })).toContainText(expected)
    await page.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
  },
)

Then('I can search lineage by asset and follow a field', async function (this: BiWorld) {
  const page = this.page
  const graph = page.getByRole('region', { name: '依赖关系图' })
  await expect(graph).toContainText('fct_trade_di')
  await page.getByLabel('搜索血缘资产').fill('ds_trade.pay_amount')
  await page
    .getByRole('region', { name: '血缘资产目录' })
    .getByRole('button', { name: /ds_trade.pay_amount/ })
    .click()
  await graph.getByRole('button', { name: '字段 · pay_amount', exact: true }).click()
  await expect(graph.getByRole('group', { name: '下游影响' })).toContainText('GMV')
  await expect(graph).not.toContainText('top_buyer_phone')
  await graph.getByRole('button', { name: '全屏查看' }).click()
  const full = page.getByRole('dialog', { name: '依赖关系图' })
  await expect(full.getByRole('group', { name: '下游影响' })).toContainText('GMV')
  await full.screenshot({ path: 'cucumber-report/center-full.png' })
  await page.keyboard.press('Escape')
  await expect(full).toHaveCount(0)
  await expect(graph.getByRole('button', { pressed: true })).toHaveAccessibleName(
    '字段 · pay_amount',
  )
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 900 })
    expect(
      await page.locator('.mine-main').evaluate((el) => el.scrollWidth <= el.clientWidth + 1),
    ).toBe(true)
    await page.screenshot({ path: 'cucumber-report/center-' + width + '.png' })
  }
})

Then('the pending graph connects both enabled jobs', async function (this: BiWorld) {
  const graph = this.page
    .getByRole('region', { name: '延迟影响' })
    .getByRole('region', { name: '依赖关系图' })
  await expect(graph).toContainText('血缘测试订阅')
  await expect(graph).toContainText('血缘测试告警')
})
