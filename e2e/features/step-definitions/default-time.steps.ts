import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import { latestAnswer } from './chat.steps.ts'
import type { BiWorld } from '../support/world.ts'

const timeout = 30_000
const config = (w: BiWorld) => w.page.getByRole('form', { name: '配置' })

Then('the time comparison dashboard should be published privately', async function (this: BiWorld) {
  const head = this.page.locator('.page-head')
  await expect(head).toContainText('已发布', { timeout })
  await expect(head).toContainText('仅自己')
})

Then('the widget should ask for a common period', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog', { name: '添加组件' })
  await expect(dialog.getByRole('status')).toContainText('时间范围')
  await expect(dialog.getByRole('table', { name: '查询结果' })).toHaveCount(0)
})

Then('the widget should preview and save its automatic snapshot', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog', { name: '添加组件' })
  await expect(dialog.getByLabel('时间', { exact: true }).locator('option:checked')).toHaveText(
    '按业务自动',
  )
  await expect(dialog.getByRole('region', { name: '预览' })).toContainText('快照日 2026-12-14', {
    timeout,
  })
  await dialog.getByLabel('标题', { exact: true }).fill('最新库存')
  await dialog.getByRole('button', { name: '添加', exact: true }).click()
  await expect(dialog).toBeHidden()
})

Then(
  'the widget {string} should use {string}',
  async function (this: BiWorld, title: string, date: string) {
    const widget = this.page.getByRole('region', { name: title, exact: true })
    await expect(widget.locator('.widget-foot')).toContainText(date, { timeout })
  },
)

// 演示日固定为 2026-12-15。核对原始表确定的汇总值，同时核对 UI 说明的实际起止日。
Then(
  'the latest answer should use {string} and include the value {string}',
  async function (this: BiWorld, period: string, value: string) {
    const answer = latestAnswer(this)
    await expect(answer.locator('.source-line')).toContainText(period, { timeout })
    await expect(
      answer
        .getByRole('table', { name: '查询结果' })
        .getByRole('cell', { name: value, exact: true }),
    ).toBeVisible()
    if (
      (await this.page.locator('.turn').count()) === 1 &&
      (await answer.textContent())?.includes('默认时间')
    ) {
      const kind = period.startsWith('快照日') ? 'snapshot' : 'sales'
      await this.page.screenshot({
        path: 'cucumber-report/default-time-' + kind + '.png',
        animations: 'disabled',
      })
    }
  },
)

Then(
  'the current turn should ask for a common period without displaying figures',
  async function (this: BiWorld) {
    const turn = this.page.locator('.turn').last()
    await expect(turn.getByRole('region', { name: '需要澄清' })).toContainText('时间范围', {
      timeout,
    })
    await expect(this.page.getByRole('button', { name: '发送', exact: true })).toBeVisible()
    await expect(latestAnswer(this)).toHaveCount(0)
    await expect(turn.getByRole('region', { name: '分析计划' })).toHaveCount(0)
    await expect(turn.getByRole('table', { name: '查询结果' })).toHaveCount(0)
    await this.page.screenshot({
      path: 'cucumber-report/default-time-clarification.png',
      animations: 'disabled',
    })
  },
)

Then('the analysis range should be {string}', async function (this: BiWorld, label: string) {
  await expect(config(this).getByLabel('范围').locator('option:checked')).toHaveText(label)
})

Then(
  'the analysis should use the single day {string}',
  async function (this: BiWorld, date: string) {
    await expect(config(this).getByLabel('开始日期')).toHaveValue(date)
    await expect(config(this).getByLabel('结束日期')).toHaveValue(date)
  },
)

Then('the analysis detail should include {string}', async function (this: BiWorld, value: string) {
  const table = this.page
    .getByRole('region', { name: '分析结果' })
    .getByRole('table', { name: '明细表' })
  await expect(table.getByRole('cell', { name: value, exact: true })).toBeVisible({ timeout })
})
