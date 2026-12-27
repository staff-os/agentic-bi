import { When, Then } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab } from './session.steps.ts'

const advice = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: '自动建模建议' })
const adopt = (w: BiWorld): Locator =>
  advice(w).getByRole('button', { name: /^采纳选中规则到草稿/ })
const joins = (w: BiWorld): Locator =>
  advice(w).getByRole('group', { name: /^关联/ }).getByRole('checkbox')

When('I extract the rules of this SQL:', async function (this: BiWorld, sql: string) {
  await this.page.getByRole('button', { name: '自动分析', exact: true }).click()
  await advice(this)
    .getByText(/^从生产 SQL 抽取业务规则/)
    .click()
  await advice(this).getByLabel('参考只读 SQL').fill(sql)
  await advice(this).getByRole('button', { name: '静态抽取并校验' }).click()
  await expect(adopt(this)).toBeVisible()
})

When('I leave the join out and adopt the rest', async function (this: BiWorld) {
  await joins(this).uncheck()
  await adopt(this).click()
})

Then('the rules should be refused because {string}', async function (this: BiWorld, text: string) {
  await expect(advice(this).getByRole('alert')).toContainText(text)
})

When('I adopt the join as well', async function (this: BiWorld) {
  await joins(this).check()
  await adopt(this).click()
  const status = advice(this).getByRole('status').filter({ hasText: '已加入当前草稿' })
  await expect(status).toContainText('dim_region')
  await expect(status).toContainText('日期范围')
  expect(await advice(this).evaluate((e) => e.scrollWidth <= e.clientWidth + 1)).toBe(true)
  await advice(this).screenshot({ path: 'cucumber-report/sql-rules.png' })
  await advice(this).getByRole('button', { name: '取消', exact: true }).click()
})

Then(
  'the draft should have the metric {string} with the condition {string}',
  async function (this: BiWorld, metric: string, condition: string) {
    await this.page.getByRole('tab', { name: /^指标/ }).click()
    const row = this.page.getByRole('row').filter({ hasText: metric })
    await expect(row).toContainText(condition)
    await this.page.getByRole('button', { name: '保存草稿' }).click()
    await expect(this.page.getByRole('button', { name: '保存草稿' })).toBeDisabled()
  },
)

const edits = (w: BiWorld): Locator => w.page.getByRole('region', { name: '高频查询编辑差异' })
const edit = (w: BiWorld, metric: string): Locator =>
  edits(w)
    .getByRole('row')
    .filter({ has: w.page.getByRole('button', { name: metric, exact: true }) })
    .filter({ hasText: '补充过滤条件' })

Then(
  'the edit on {string} should be listed for follow-up with the advice {string}',
  async function (this: BiWorld, metric: string, text: string) {
    await openTab(this, '口径治理')
    await this.page
      .getByRole('navigation', { name: '治理模块' })
      .getByRole('button', { name: '业务概念' })
      .click()
    await this.page.getByRole('button', { name: '知识缺口', exact: true }).click()
    await expect(edit(this, metric).first()).toContainText(text)
    await edits(this).screenshot({ path: 'cucumber-report/query-differences.png' })
  },
)

When('I mark the edit on {string} as handled', async function (this: BiWorld, metric: string) {
  const before = await edit(this, metric).count()
  await edit(this, metric).first().getByRole('button', { name: '标记已处理' }).click()
  await expect(edit(this, metric)).toHaveCount(before - 1)
})

Then('the edit should be in the handled list and can be restored', async function (this: BiWorld) {
  await edits(this)
    .getByText(/^处理记录/)
    .click()
  const handled = edits(this).getByRole('list', { name: '编辑差异处理记录' }).getByRole('listitem')
  await expect(handled.first()).toContainText('已处理 · sam')
  await handled.first().getByRole('button', { name: '恢复' }).click()
})

Then('I can open the metric {string} from the edit', async function (this: BiWorld, name: string) {
  await edit(this, name).first().getByRole('button', { name, exact: true }).click()
  await expect(this.page.getByRole('heading', { name: new RegExp(name) }).first()).toBeVisible()
})
