import { Given, Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

const share = {
  version: 'semq/v1',
  metrics: [
    { metric: 'gmv', projection: { operation: 'subset', field: 'channel', value: '推荐' } },
    { metric: 'gmv' },
  ],
  time: { range: { start: '2026-12-01', end: '2026-12-07' } },
  derived: [{ name: 'fraction', expr: 'ratio(projected_measure, gmv)' }],
}

Given(
  '{string} has a draft dashboard {string} with a fixed-period share table',
  async function (this: BiWorld, user: string, title: string) {
    const { api, token } = await signedIn(user)
    try {
      const { id } = await send<{ id: string }>(api, token, 'post', '/api/v1/dashboards', { title })
      await send(api, token, 'post', `/api/v1/dashboards/${id}/widgets`, {
        id: 'new',
        kind: 'table',
        title: '原始占比',
        query: share,
        followTime: false,
      })
    } finally {
      await api.dispose()
    }
  },
)

When(
  'I rename the protected share table to {string}',
  async function (this: BiWorld, title: string) {
    const region = this.page.getByRole('region', { name: '原始占比' })
    await region.getByRole('button', { name: '编辑', exact: true }).click()
    const dialog = this.page.getByRole('dialog', { name: '编辑组件' })
    await expect(dialog.getByText(/只能调整标题和布局/)).toBeVisible()
    await expect(dialog.getByLabel('时间', { exact: true })).toHaveCount(0)
    await dialog.getByLabel('标题', { exact: true }).fill(title)
    await dialog.getByRole('button', { name: '保存组件' }).click()
    await this.page.getByRole('button', { name: '保存草稿' }).click()
    await expect(this.page.getByText(/草稿已保存/)).toBeVisible()
  },
)

Then(
  '{string} should see the original calculation under {string} on {string}',
  async function (this: BiWorld, user: string, title: string, board: string) {
    const { api, token } = await signedIn(user)
    try {
      const all = await send<{ id: string; title: string }[]>(
        api,
        token,
        'get',
        '/api/v1/dashboards',
      )
      const saved = all.find((row) => row.title === board)
      if (!saved) throw new Error('Missing dashboard')
      const view = await send<{ draft: { widgets: unknown[] } }>(
        api,
        token,
        'get',
        `/api/v1/dashboards/${saved.id}`,
      )
      expect(view.draft.widgets).toHaveLength(1)
      expect(view.draft.widgets[0]).toMatchObject({ title, query: share, followTime: false })
    } finally {
      await api.dispose()
    }
  },
)

Then('switching to an unrelated metric should require a new alert', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog', { name: '新建告警' })
  const metric = dialog.getByLabel('指标', { exact: true })
  await metric.selectOption('order_cnt')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog.getByRole('alert').filter({ hasText: '指标不同' })).toBeVisible()
  await dialog.getByRole('button', { name: '清空并另建告警' }).click()
  await expect(metric).toHaveValue('')
  await expect(dialog.getByLabel('名称')).toHaveValue('')
  await expect(dialog.getByRole('button', { name: '保存', exact: true })).toBeDisabled()
  await dialog.getByRole('button', { name: '取消' }).click()
})
