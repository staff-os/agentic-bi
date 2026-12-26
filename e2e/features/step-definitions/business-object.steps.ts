import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const label = '交易日业务对象'
const key = 'trade_day_object'

When('I submit the daily trade object for review', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '业务对象', exact: true }).click()
  await page.getByRole('button', { name: '新建定义' }).click()
  const editor = page.getByRole('dialog', { name: '新建定义' })
  await editor.getByLabel('名称', { exact: true }).fill(label)
  await editor.getByLabel('标识', { exact: true }).fill(key)
  await editor.getByLabel('数据集', { exact: true }).selectOption('ds_trade')
  const fields = editor.getByRole('group', { name: '身份字段' })
  for (const field of ['province', 'channel', 'dt']) {
    await fields.getByRole('checkbox', { name: new RegExp('· ' + field + '$') }).check()
  }
  await editor.getByRole('button', { name: '保存草稿' }).click()
  const detail = page.getByRole('dialog', { name: '定义详情' })
  await detail.getByRole('button', { name: '校验定义' }).click()
  await detail.getByRole('button', { name: '提交审批' }).click()
})

Then('I cannot approve the business definition I submitted', async function (this: BiWorld) {
  const detail = this.page.getByRole('dialog', { name: '定义详情' })
  await expect(detail).toContainText('待审批')
  await expect(detail.getByRole('button', { name: '通过审批' })).toHaveCount(0)
})

When('I review and publish the daily trade object', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '业务对象', exact: true }).click()
  await page.getByRole('button', { name: label }).click()
  const detail = page.getByRole('dialog', { name: '定义详情' })
  await expect(detail).toContainText('province + channel + dt')
  for (const name of ['通过审批', '发布定义', '确认发布']) {
    await detail.getByRole('button', { name, exact: true }).click()
  }
  await expect(detail).toContainText('已发布')
})

Then('the catalog retains the published daily trade definition', async function (this: BiWorld) {
  const page = this.page
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: label }).click()
  const detail = page.getByRole('dialog', { name: '定义详情' })
  await expect(detail).toContainText('v1 · 已发布')
  await expect(detail).toContainText(key)
  await expect(detail.getByRole('button', { name: '创建新修订' })).toBeVisible()
})
