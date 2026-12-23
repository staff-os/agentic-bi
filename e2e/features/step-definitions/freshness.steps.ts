import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

Then(
  'the dataset {string} should have data up to {string}',
  async function (this: BiWorld, name: string, day: string) {
    const table = this.page.locator('table', {
      has: this.page.getByRole('columnheader', { name: '数据截至' }),
    })
    const row = table.getByRole('row', { name: new RegExp(name) })
    const index = await table
      .getByRole('columnheader')
      .allTextContents()
      .then((h) => h.indexOf('数据截至'))
    await expect(row.getByRole('cell').nth(index)).toHaveText(day)
  },
)

Then(
  'the dataset freshness should be {string} with data up to {string}',
  async function (this: BiWorld, status: string, day: string) {
    const panel = this.page.getByRole('tabpanel')
    await expect(panel.locator('dd .badge')).toHaveText(status)
    await expect(panel.locator('dt', { hasText: '数据截至' }).locator('+ dd')).toHaveText(day)
  },
)

Then('the update rule should read {string}', async function (this: BiWorld, text: string) {
  await expect(this.page.getByRole('tabpanel').getByText(text)).toBeVisible()
})

Then(
  'the notification call for {string} should be shown',
  async function (this: BiWorld, key: string) {
    await expect(this.page.getByLabel('通知接口')).toContainText(
      `/api/v1/freshness/datasets/${key}/updated`,
    )
  },
)

When('I mark the dataset as updated', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '标记为已更新' }).click()
})

Then('I should be told cached results were dropped', async function (this: BiWorld) {
  await expect(this.page.getByRole('status')).toContainText('缓存的结果已失效')
})

Then(
  'the answer should say the data is up to {string}',
  async function (this: BiWorld, day: string) {
    await expect(
      this.page.getByRole('region', { name: '回答' }).last().getByText(`数据截至 ${day}`),
    ).toBeVisible()
  },
)

When('I turn on the daily sync at {string}', async function (this: BiWorld, time: string) {
  const box = this.page.getByRole('group', { name: '定时同步' })
  await box.getByLabel('自动同步元数据').check()
  await box.getByLabel('同步时间').fill(time)
  await box.getByRole('button', { name: '保存' }).click()
})

Then('the daily sync should be on at {string}', async function (this: BiWorld, time: string) {
  const box = this.page.getByRole('group', { name: '定时同步' })
  await expect(box.getByRole('status')).toHaveText(`已开启，每天 ${time} 同步。`)
  await expect(box).toContainText(`下次：`)
  await expect(box.getByLabel('同步时间')).toHaveValue(time)
})

When(
  'I schedule the sync for {string} at {string}',
  async function (this: BiWorld, day: string, time: string) {
    const box = this.page.getByRole('group', { name: '定时同步' })
    await box.getByLabel('自动同步元数据').check()
    await box.getByLabel('同步周期').selectOption('WEEKLY')
    await box.getByLabel('星期').selectOption(day)
    await box.getByLabel('同步时间').fill(time)
    await box.getByRole('button', { name: '保存' }).click()
    await expect(box.getByRole('status')).toHaveText(`已开启，每${day} ${time} 同步。`)
  },
)

When('I open the new alert dialog', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '新建告警' }).click()
})

Then(
  'the alert should wait up to {string} for its data',
  async function (this: BiWorld, hours: string) {
    const box = this.page.getByRole('group', { name: '数据就绪' })
    await expect(box.getByLabel('数据未按时更新时等待')).toBeChecked()
    await expect(box.getByLabel('最长等待').locator('option:checked')).toHaveText(hours)
  },
)

When(
  'I declare an update every hour within {string} and {string}',
  async function (this: BiWorld, from: string, to: string) {
    const panel = this.page.getByRole('tabpanel')
    await panel.getByLabel('声明更新时效').check()
    await panel.getByLabel('更新频率').selectOption('HOUR')
    await panel.getByLabel('开始产生数据').fill(from)
    await panel.getByLabel('停止产生数据').fill(to)
  },
)

When(
  'I check freshness by the partition column {string}',
  async function (this: BiWorld, column: string) {
    await this.page.getByRole('tabpanel').getByLabel('检查的列').selectOption(column)
  },
)

const delayImpact = (w: BiWorld) => w.page.getByRole('region', { name: '延迟影响' })

When('I look up what a delay affects', async function (this: BiWorld) {
  await delayImpact(this).getByRole('button', { name: '查看受影响的内容' }).click()
})

Then('the affected metrics should include {string}', async function (this: BiWorld, name: string) {
  await expect(delayImpact(this).getByRole('heading', { name: /^待发送/ })).toBeVisible()
  await expect(delayImpact(this).getByText(name, { exact: false }).last()).toBeVisible()
})
