import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signedIn, send } from './dashboard.steps.ts'
import { openTab } from './session.steps.ts'

const url = '/api/v1/metrics/pay_cvr'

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
