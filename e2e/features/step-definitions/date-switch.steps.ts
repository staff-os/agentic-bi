import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

const DATA_TIMEOUT = 30_000

const split = (w: BiWorld): Locator => w.page.getByRole('region', { name: '按日期切换底表' })

const answer = (w: BiWorld): Locator => w.page.getByRole('region', { name: '回答' }).last()

const widget = (w: BiWorld, title: string): Locator =>
  w.page.getByRole('region', { name: title, exact: true })

const shiftDay = (day: string, days: number): string => {
  const d = new Date(`${day}T00:00:00Z`)
  d.setUTCDate(d.getUTCDate() + days)
  return d.toISOString().slice(0, 10)
}

When(
  'I split the table by date with {string} before {string}',
  async function (this: BiWorld, table: string, day: string) {
    const panel = split(this)
    await panel.getByRole('button', { name: '配置分段底表' }).click()
    await expect(panel.getByRole('alert')).toContainText('请为每一段选择底表')
    await panel.getByLabel('第 1 段底表').selectOption(table)
    await panel.getByLabel('第 2 段起始日期').fill(day)
    // 上一段的结束日期随切换日填好。
    await expect(panel.getByLabel('第 1 段结束日期')).toHaveValue(shiftDay(day, -1))
  },
)

Then('the split should have no problems', async function (this: BiWorld) {
  await expect(split(this).getByRole('table', { name: '分段底表' })).toBeVisible()
  await expect(split(this).getByRole('alert')).toHaveCount(0)
})

When('I end the first table on {string}', async function (this: BiWorld, day: string) {
  const end = split(this).getByLabel('第 1 段结束日期')
  // 先清空，与下一段脱开，再填写新的日期。
  await end.fill('')
  await end.fill(day)
})

Then('the split should be refused with {string}', async function (this: BiWorld, text: string) {
  await expect(split(this).getByRole('alert')).toContainText(text)
})

When('I go back to the split from the publish dialog', async function (this: BiWorld) {
  await this.page
    .getByRole('dialog', { name: '发布数据集' })
    .getByRole('listitem')
    .filter({ hasText: '2026-08-11' })
    .getByRole('button', { name: '去修改' })
    .click()
  await expect(split(this)).toBeVisible()
})

Then(
  'the total of {string} from {string} to {string} should add up across {string}',
  async function (this: BiWorld, metric: string, start: string, end: string, day: string) {
    const { api, token } = await signedIn('sam')
    const total = async (from: string, to: string): Promise<number> => {
      const r = await send<{ rows: Record<string, number>[] }>(
        api,
        token,
        'post',
        '/api/v1/query',
        {
          version: 'semq/v1',
          metrics: [{ metric }],
          time: { range: { start: from, end: to } },
        },
      )
      return Number(r.rows[0]?.[metric])
    }
    try {
      const old = await total(start, shiftDay(day, -1))
      const fresh = await total(day, end)
      expect(old).toBeGreaterThan(0)
      expect(fresh).toBeGreaterThan(0)
      expect(await total(start, end)).toBe(old + fresh)
    } finally {
      await api.dispose()
    }
  },
)

Then('the answer should note {string}', async function (this: BiWorld, text: string) {
  await expect(answer(this).getByRole('note').filter({ hasText: text })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

Then('the answer should not note {string}', async function (this: BiWorld, text: string) {
  await expect(answer(this).getByRole('table', { name: '查询结果' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
  await expect(answer(this).getByRole('note').filter({ hasText: text })).toHaveCount(0)
})

When(
  'I set the date the caliber applies from to {string}',
  async function (this: BiWorld, day: string) {
    await this.page
      .getByRole('region', { name: /^修改口径/ })
      .getByLabel('口径生效日期（选填）')
      .fill(day)
  },
)

Then('the review should say the caliber applies {string}', async function (this: BiWorld, text) {
  await expect(this.page.getByRole('region', { name: /待评审/ })).toContainText(text)
})

Then('the analysis should note {string}', async function (this: BiWorld, text: string) {
  await expect(
    this.page.getByRole('region', { name: '分析结果' }).getByRole('note').filter({ hasText: text }),
  ).toBeVisible({ timeout: DATA_TIMEOUT })
})

Then(
  'the widget {string} should warn {string}',
  async function (this: BiWorld, title: string, text: string) {
    await expect(widget(this, title).getByRole('note').filter({ hasText: text })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
  },
)

Then(
  'the widget {string} should not warn {string}',
  async function (this: BiWorld, title: string, text: string) {
    await expect(widget(this, title).locator('.kpi-value')).toBeVisible({ timeout: DATA_TIMEOUT })
    await expect(widget(this, title).getByRole('note').filter({ hasText: text })).toHaveCount(0)
  },
)
