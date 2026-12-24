import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signedIn, send } from './dashboard.steps.ts'
import { openTab } from './session.steps.ts'

const url = '/api/v1/metrics/pay_cvr'

Then('I can inspect the impact of the payment field', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '查看字段影响 pay_amount', exact: true }).click()
  const dialog = this.page.getByRole('dialog', { name: /字段影响分析/ })
  const graph = dialog.getByRole('region', { name: '依赖关系图' })
  await graph.getByRole('button', { name: '字段 · pay_amount', exact: true }).click()
  await expect(graph.getByRole('group', { name: '上游来源' })).toContainText('交易渠道日汇总')
  await expect(graph.getByRole('group', { name: '下游影响' })).toContainText('GMV')
  await this.page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
})

Then('I can trace GMV to its sources', async function (this: BiWorld) {
  const graph = this.page.getByRole('region', { name: '依赖关系图' })
  await graph.getByRole('button', { name: '关联指标 · GMV', exact: true }).click()
  const up = graph.getByRole('group', { name: '上游来源' })
  await expect(up).toContainText('pay_amount')
  await expect(up).toContainText('交易渠道日汇总')
  await expect(graph.getByRole('group', { name: '下游影响' })).toContainText('上周各渠道的GMV')
  await graph.screenshot({ path: 'cucumber-report/metric-graph.png' })
})

Then('I can compare current references with the unchanged draft', async function (this: BiWorld) {
  const panel = this.page.getByRole('region', { name: '影响范围', exact: true })
  await expect(panel).toContainText('有效访客总数')
  await this.page.getByRole('button', { name: '草稿变更', exact: true }).click()
  await expect(panel).toContainText('未找到已确认的引用')
  await panel.getByRole('button', { name: '变更前', exact: true }).click()
  await expect(panel).toContainText('此版本没有可见的变更路径')
  await this.page.getByRole('button', { name: '当前引用', exact: true }).click()
  await expect(panel).toContainText('有效访客总数')
})

Then(
  'I can filter dataset references in {string} for {string}',
  async function (this: BiWorld, theme: string, title: string) {
    const { page } = this
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
    await page.getByRole('tab', { name: '影响分析' }).click()
    const panel = page.getByRole('region', { name: '影响范围', exact: true })
    const graph = panel.getByRole('region', { name: '依赖关系图' })
    const board = '已发布看板 · ' + title
    await graph.getByRole('button', { name: board, exact: true }).click()
    const up = graph.getByRole('group', { name: '上游来源' })
    await expect(up).toContainText('交易渠道日汇总')
    await expect(up).toContainText('图表 · 成交额')
    await up.getByRole('button', { name: '字段 · is_test_account' }).click()
    const down = graph.getByRole('group', { name: '下游影响' })
    await expect(down).toContainText(board)
    await down.getByRole('button', { name: '关联指标 · GMV', exact: true }).click()
    await expect(up).toContainText('is_test_account')
    await expect(down).toContainText(board)
    await graph.screenshot({ path: 'cucumber-report/graph-' + theme + '.png' })
    expect(
      await graph
        .locator('.bi-network-scroll')
        .evaluate((el) => el.scrollWidth <= el.clientWidth + 1),
    ).toBe(true)
    await page.setViewportSize({ width: 390, height: 850 })
    await down.getByRole('button', { name: board, exact: true }).click()
    await expect(up).toContainText('图表 · 成交额')
    await expect(graph.getByRole('button', { pressed: true, name: board })).toBeInViewport()
    await page.setViewportSize({ width: 1280, height: 850 })
    await graph.getByRole('button', { name: '查看全图' }).click()
    const chart = panel.getByRole('group', { name: '按资产类型筛选' })
    const filter = chart.getByRole('button', { name: /已验证问句/ })
    await expect(filter).toBeVisible({ timeout: 15000 })
    await expect(chart.getByRole('button', { name: /关联指标/ })).toBeVisible()
    await filter.click()
    await expect(filter).toHaveAttribute('aria-pressed', 'true')
    await expect(panel.getByRole('heading', { name: /关联指标/ })).toHaveCount(0)
    const row = panel.locator('details').filter({ hasText: '本月各大区支付转化率' }).first()
    await row.locator('summary').click()
    await expect(row).toContainText('交易渠道日汇总 → area → 维度 · 本月各大区支付转化率')
    await expect(row).toContainText('支付转化率 → 本月各大区支付转化率')
    await row.getByRole('button', { name: '单项试编译' }).click()
    await expect(row).toContainText('试编译通过')
    for (const width of [1280, 390]) {
      await page.setViewportSize({ width, height: 850 })
      expect(
        await panel.evaluate(
          (e) =>
            e.scrollWidth <= e.clientWidth + 1 &&
            e.getBoundingClientRect().right <= window.innerWidth,
        ),
      ).toBe(true)
      await panel.screenshot({ path: 'cucumber-report/dataset-' + theme + '-' + width + '.png' })
    }
    expect(errors).toEqual([])
  },
)

When(
  'I inspect a proposed conversion definition in {string}',
  { timeout: 60000 },
  async function (this: BiWorld, theme: string) {
    const { api, token } = await signedIn('sam')
    const { page } = this
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    let path = ''
    let submitted = false
    try {
      const change = await send<{ version: number }>(api, token, 'post', url + '/changes', {
        definition: {
          numerator: { fn: 'SUM', field: 'pay_user_cnt' },
          denominator: { fn: 'SUM', field: 'visit_user_cnt' },
          filters: [
            { field: 'is_test_account', op: 'eq', values: [0] },
            { field: 'channel', op: 'ne', values: ['直播'] },
          ],
          timeField: 'dt',
          additivity: 'NON_ADDITIVE',
        },
        reason: '影响分析测试，排除直播',
      })
      path = url + '/changes/' + change.version
      await send(api, token, 'post', path + '/submit')
      submitted = true
      if (theme === 'dark') await page.getByRole('button', { name: /切换主题/ }).click()
      await openTab(this, '口径治理')
      await page.getByRole('button', { name: '评审「支付转化率」v' + change.version }).click()
      const panel = page.getByRole('region', { name: '影响范围', exact: true })
      await panel.getByRole('button', { name: '查看影响范围' }).click()
      await expect(panel).toContainText('已验证问句', { timeout: 15000 })
      if (process.env.E2E_IMPACT_NEO4J === '1') {
        await expect(async () => {
          await panel.getByRole('button', { name: '刷新影响范围' }).click()
          await expect(panel).toContainText('Neo4j', { timeout: 2500 })
        }).toPass({ timeout: 20000 })
      }
      const graph = panel.getByRole('region', { name: '依赖关系图' })
      await expect(graph).toContainText('pay_cvr@v' + change.version)
      await graph.getByRole('button', { name: '变更前' }).click()
      await expect(graph).toContainText('pay_cvr@v2')
      const row = panel.locator('details').filter({ hasText: '本月各大区支付转化率' }).first()
      await row.locator('summary').click()
      await expect(row.locator('p').first()).toContainText('支付转化率 → 本月各大区支付转化率')
      await row.getByRole('button', { name: '单项试编译' }).click()
      await expect(row).toContainText('试编译通过，未执行取数')
      await expect(panel).not.toContainText('期末库存')
      expect(await panel.evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(true)
      await panel.screenshot({ path: 'cucumber-report/impact-' + theme + '.png' })
      expect(errors).toEqual([])
    } finally {
      const headers = { Authorization: 'Bearer ' + token }
      if (submitted) await api.post(path + '/withdraw', { headers })
      if (path) expect((await api.delete(path, { headers })).ok()).toBe(true)
      await api.dispose()
    }
  },
)

Then('the published conversion definition should be unchanged', async function () {
  const { api, token } = await signedIn('sam')
  try {
    const detail = await send<{ current: { caliberId: string } }>(api, token, 'get', url)
    expect(detail.current.caliberId).toBe('pay_cvr@v2')
  } finally {
    await api.dispose()
  }
})
