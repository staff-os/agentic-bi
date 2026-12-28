import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

Then(
  'the dataset {string} should have data up to {string}',
  async function (this: BiWorld, name: string, day: string) {
    await this.page.getByRole('button', { name: '紧凑表格', exact: true }).click()
    await this.page.getByLabel('搜索数据集', { exact: true }).fill(name)
    const table = this.page.getByRole('table', { name: '数据集', exact: true })
    const row = table.getByRole('row', { name: new RegExp(name) })
    // Read too early, there are no headers, and column -1 would be the last one.
    await expect(table).toBeVisible()
    const index = await table
      .getByRole('columnheader')
      .allTextContents()
      .then((h) => h.indexOf('数据截至'))
    expect(index).toBeGreaterThanOrEqual(0)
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
  await this.page.getByRole('button', { name: /定时同步/ }).click()
  const box = this.page.getByRole('group', { name: '定时同步' })
  await box.getByLabel('自动同步元数据').check()
  await box.getByLabel('同步时间').fill(time)
  await this.page
    .getByRole('dialog', { name: '定时同步' })
    .getByRole('button', { name: '保存' })
    .click()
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
    await this.page.getByRole('button', { name: /定时同步/ }).click()
    const box = this.page.getByRole('group', { name: '定时同步' })
    await box.getByLabel('自动同步元数据').check()
    await box.getByLabel('同步周期').selectOption('WEEKLY')
    await box.getByLabel('星期').selectOption(day)
    await box.getByLabel('同步时间').fill(time)
    await this.page
      .getByRole('dialog', { name: '定时同步' })
      .getByRole('button', { name: '保存' })
      .click()
    await expect(box.getByRole('status')).toHaveText(`已开启，每${day} ${time} 同步。`)
    await this.page.getByRole('button', { name: '关闭弹窗' }).click()
    await expect(this.page.getByRole('button', { name: /定时同步/ })).toContainText(time)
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

const quality = (w: BiWorld) => w.page.getByRole('region', { name: '数据质量' })

When(
  'I check {string} for missing values and {string} as the key',
  async function (this: BiWorld, field: string, key: string) {
    const panel = quality(this)
    await panel.getByLabel('自动检查数据质量').check()
    await panel.getByLabel('添加空值率检查').selectOption({ label: field })
    await panel.getByLabel(`${field}空值率上限`).fill('5')
    await panel.getByLabel('添加主键字段').selectOption({ label: key })
    await panel.getByLabel('检查行数突变').check()
    await panel.getByRole('button', { name: '保存检查项' }).click()
    await expect(panel.getByRole('status')).toHaveText('已保存并检查。')
  },
)

Then(
  'the quality check {string} should be {string}',
  async function (this: BiWorld, name: string, outcome: string) {
    const row = quality(this).getByRole('row').filter({ hasText: name })
    await expect(row.locator('.badge')).toHaveText(outcome)
  },
)

When('I turn the quality checks off', async function (this: BiWorld) {
  await quality(this).getByLabel('自动检查数据质量').uncheck()
  await quality(this).getByRole('button', { name: '保存检查项' }).click()
})

Then('I should be told the quality checks were saved', async function (this: BiWorld) {
  await expect(quality(this).getByRole('status')).toHaveText('已保存。')
})
