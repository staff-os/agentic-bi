import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

async function confirmRemoval(
  page: Page,
  trigger: Locator,
  title: string,
  name: string,
  impact: string,
) {
  const dialog = page
    .locator('dialog[open]')
    .filter({ has: page.getByRole('heading', { name: title + '？' }) })
  await trigger.click()
  await expect(dialog).toContainText(name)
  await expect(dialog).toContainText(impact)
  const confirm = dialog.getByRole('button', { name: '确认删除' })
  await expect(confirm).not.toBeFocused()
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(trigger).toBeFocused()
  await trigger.click()
  await confirm.click()
  await expect(dialog).toBeHidden()
}

When('I delete the saved question {string}', async function (this: BiWorld, name: string) {
  const saved = this.page.getByRole('group', { name: '我的常用问题' })
  await saved.getByRole('button', { name: '管理' }).click()
  const trigger = saved.getByRole('button', { name: `删除常用问题「${name}」` })
  await confirmRemoval(this.page, trigger, '删除常用问题', name, '历史会话会保留')
  await expect(saved.getByRole('button', { name, exact: true })).toHaveCount(0)
})

When('I delete the shared analysis {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: '← 分析' }).click()
  const row = this.page.getByRole('row').filter({ hasText: name })
  await confirmRemoval(
    this.page,
    row.getByRole('button', { name: '删除' }),
    '删除分析',
    name,
    '其他人将无法再打开',
  )
  await expect(row).toHaveCount(0)
})

Then(
  'I can delete the dashboard {string} with its history',
  async function (this: BiWorld, name: string) {
    const trigger = this.page.getByRole('button', { name: '删除', exact: true })
    await confirmRemoval(this.page, trigger, '删除看板', name, '版本历史')
    await expect(
      this.page.getByRole('table', { name: '看板列表' }).or(this.page.getByText(/^还没有看板/)),
    ).toBeVisible()
    await expect(this.page.getByRole('row').filter({ hasText: name })).toHaveCount(0)
  },
)

Then('I can delete the draft dataset {string}', async function (this: BiWorld, name: string) {
  const trigger = this.page.locator('.page-head').getByRole('button', { name: '删除', exact: true })
  await confirmRemoval(this.page, trigger, '删除数据集', name, '不可撤销')
  await expect(this.page.getByRole('table', { name: '数据集', exact: true })).toBeVisible()
  // 已删除的草稿也不能通过分页之外的名称检索找到。
  await this.page.getByLabel('搜索数据集', { exact: true }).fill(name)
  await expect(this.page.getByText(/没有符合条件的数据集/)).toBeVisible()
  await expect(this.page.getByRole('button', { name, exact: true })).toHaveCount(0)
})

Then(
  'I can save and delete the caliber draft of {string}',
  async function (this: BiWorld, name: string) {
    await this.page.getByRole('button', { name: '保存草稿' }).click()
    const resume = this.page.getByRole('button', { name: /^继续修改 v/ })
    await resume.click()
    const trigger = this.page.getByRole('button', { name: '删除草稿' })
    await confirmRemoval(this.page, trigger, '删除口径草稿', name + ' · v', '不影响已发布的口径')
    await expect(this.page.getByRole('status').filter({ hasText: '已删除草稿' })).toBeVisible()
  },
)

Then(
  'I can delete the group {string} after checking the impact',
  async function (this: BiWorld, name: string) {
    const trigger = this.page.getByRole('button', { name: '删除用户组 ' + name })
    await confirmRemoval(this.page, trigger, '删除用户组', name, '属性和密级')
    await expect(trigger).toHaveCount(0)
  },
)

Then(
  'I can delete the monitor {string} from {string}',
  async function (this: BiWorld, name: string, type: string) {
    const row = this.page
      .getByRole('table', { name: type })
      .getByRole('row')
      .filter({ hasText: name })
    const trigger = row
      .locator('xpath=following-sibling::tr[1]')
      .getByRole('button', { name: '删除' })
    await confirmRemoval(this.page, trigger, '删除' + type, name, '已发出的消息会保留')
    await expect(row).toHaveCount(0)
  },
)
