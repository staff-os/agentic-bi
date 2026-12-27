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
  await editor.getByRole('checkbox', { name: /GMV · gmv$/ }).check()
  await editor.getByRole('button', { name: '保存草稿' }).click()
  const detail = page.getByRole('dialog', { name: '定义详情' })
  await expect(detail).toContainText(label)
  await detail.screenshot({ path: 'cucumber-report/definition-detail.png' })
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
  await detail.getByRole('button', { name: '通过审批', exact: true }).click()
  const publish = detail.getByRole('button', { name: '发布定义', exact: true })
  await publish.click()
  const confirm = page.getByRole('dialog', { name: '发布定义', exact: true })
  await expect(confirm).toContainText(label)
  await page.keyboard.press('Escape')
  await expect(publish).toBeFocused()
  await publish.click()
  await confirm.getByRole('button', { name: '确认发布' }).click()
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

Then('I validate the selected business definition as a release', async function (this: BiWorld) {
  const page = this.page
  await page.keyboard.press('Escape')
  await page.getByText('发布包与效果跟踪', { exact: true }).click()
  await page.getByRole('checkbox', { name: new RegExp(label) }).check()
  await page.getByRole('button', { name: '建立发布包' }).click()
  await page.getByRole('button', { name: '试编译', exact: true }).click()
  const submit = page.getByRole('button', { name: '提交发布包' })
  await expect(submit).toBeVisible({ timeout: 30000 })
  await submit.click()
  const confirm = page.getByRole('dialog', { name: '提交发布包' })
  await expect(confirm).toContainText(label)
  await confirm.getByRole('button', { name: '取消' }).click()
  await expect(submit).toBeFocused()
  await page.getByRole('button', { name: '校验结果' }).click()
  await expect(page.getByRole('dialog', { name: '校验结果' })).toContainText('退化 0')
})

When('I query the published business object by province', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '对象问数', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '对象问数' })
  await dialog.getByLabel('业务对象或事件').selectOption({ label: label + ' · ' + key + ' · v1' })
  await dialog.getByLabel('查询指标').selectOption('gmv')
  await dialog.getByLabel('开始日期').fill('2026-12-07')
  await dialog.getByLabel('结束日期').fill('2026-12-13')
  await dialog.getByLabel('分组维度').selectOption('province')
  await dialog.getByRole('button', { name: '核对条件' }).click()
  await expect(dialog).toContainText('2026-12-07 至 2026-12-13')
  await dialog.getByRole('button', { name: '确认取数' }).click()
  await expect(dialog).toHaveCount(0)
})

Then('I can recompute the answer for the original dates', async function (this: BiWorld) {
  const page = this.page
  await page.getByRole('button', { name: '核对依据', exact: true }).first().click()
  const panel = page.getByRole('dialog', { name: '核对依据' })
  await expect(panel).toContainText('2026-12-07 至 2026-12-13')
  await panel.getByRole('button', { name: '按原日期重算' }).click()
  await expect(panel.getByRole('table', { name: '查询结果' })).toHaveCount(2)
  await expect(panel).toContainText('本次重算')
})
