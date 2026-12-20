import { After, Given, Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

Given('I use the {string} theme for analysis', async function (this: BiWorld, theme: string) {
  const button = this.page.getByRole('button', { name: /切换主题/ })
  if (theme === 'dark') await button.click()
  await expect(button).toHaveAccessibleName(theme === 'dark' ? /深色主题/ : /浅色主题/)
})

Then('the inventory plan should have five untouched steps', async function (this: BiWorld) {
  const plans = this.page.getByRole('region', { name: '分析计划' })
  await expect(plans).toHaveCount(2)
  const stock = plans.last()
  await expect(stock.getByRole('button', { name: '确认并执行' })).toBeEnabled()
  await expect(stock.locator('li[data-status="TODO"]')).toHaveCount(5)
  await expect(stock).not.toContainText('GMV')
  const pane = this.page.getByRole('complementary', { name: '研报预览' })
  await expect(pane).toContainText('期末库存')
  await expect(pane).not.toContainText('直播推流平台故障')
  await expect(pane).toContainText('0/5')
})

Then('the inventory stop should not change the GMV plan', async function (this: BiWorld) {
  const plans = this.page.getByRole('region', { name: '分析计划' })
  await expect(plans).toHaveCount(2)
  const stock = plans.last()
  await expect(stock.locator('li[data-status="ABANDONED"]')).toHaveCount(4, { timeout: 20000 })
  await expect(stock.locator('li[data-status="DONE"]')).toHaveCount(1)
  await expect(stock).toContainText('变化不显著')
  await expect(stock).not.toContainText('GMV')
  await expect(plans.first().locator('li[data-status="DONE"]')).toHaveCount(5)
  await expect(plans.first()).toContainText('直播推流平台故障')
  await expect(plans.first()).not.toContainText('库存')
  const pane = this.page.getByRole('complementary', { name: '研报预览' })
  await expect(pane).toContainText('变化不显著')
  await expect(pane).not.toContainText('直播推流平台故障')
})
When('I reload and reopen the most recent attribution', async function (this: BiWorld) {
  await this.page.reload()
  await this.page
    .getByRole('navigation', { name: '会话列表' })
    .getByRole('button', { name: '为什么上周华东GMV下滑了', exact: true })
    .first()
    .click()
})

const emptyName = '验收无指标流量表'
const emptyKey = 'e2e_empty_scope'
Given('a published dataset has no metrics', async function (this: BiWorld) {
  const { api, token } = await signedIn('sam')
  try {
    await send(api, token, 'post', '/api/v1/datasets', {
      key: emptyKey,
      name: emptyName,
      domain: 'trade',
      dataSource: 'warehouse',
      table: 'fct_traffic_di',
    })
    this.notes.set('emptyDataset', emptyKey)
    await send(api, token, 'post', '/api/v1/datasets/' + emptyKey + '/publish?version=0')
    const session = await send<{ id: string }>(api, token, 'post', '/api/v1/sessions', {
      title: '无指标拒绝验证',
    })
    this.notes.set('emptySession', session.id)
    const res = await api.post('/api/v1/sessions/' + session.id + '/messages', {
      headers: { Authorization: 'Bearer ' + token },
      data: { text: '上周浏览量', datasets: [emptyKey] },
    })
    expect(res.status()).toBe(400)
    expect(await res.text()).toContain('暂无可用指标')
  } finally {
    await api.dispose()
  }
})

After({ tags: '@plan-isolation' }, async function (this: BiWorld) {
  if (!this.notes.has('emptyDataset')) return
  const { api, token } = await signedIn('sam')
  try {
    const headers = { Authorization: 'Bearer ' + token }
    const sid = this.notes.get('emptySession')
    if (sid) expect((await api.delete('/api/v1/sessions/' + sid, { headers })).ok()).toBe(true)
    expect((await api.delete('/api/v1/datasets/' + emptyKey, { headers })).ok()).toBe(true)
  } finally {
    await api.dispose()
  }
})

Then('the empty dataset should explain why asking is disabled', async function (this: BiWorld) {
  const card = this.page.getByRole('article', { name: emptyName })
  await expect(card).toContainText('暂无可用指标')
  await expect(card.getByRole('button', { name: '去提问' })).toBeDisabled()
  await expect(
    this.page
      .getByRole('article', { name: '交易渠道日汇总' })
      .getByRole('button', { name: '去提问' }),
  ).toBeEnabled()
})

Then(
  'the picker should reject the empty dataset with the mouse and keyboard',
  async function (this: BiWorld) {
    const page = this.page
    const list = page.getByRole('listbox', { name: '选择数据' })
    await page.getByRole('button', { name: '@ 选择数据' }).click()
    await expect(list).toContainText('交易渠道日汇总')
    await expect(list).not.toContainText(emptyName)
    const search = page.getByLabel('搜索数据')
    await search.fill(emptyName)
    await expect(list).toContainText('暂无可用指标')
    await search.press('Enter')
    await expect(list).toBeVisible()
    await search.press('Escape')
    const prompt = page.getByRole('textbox', { name: '问题', exact: true })
    await prompt.fill('@' + emptyName)
    await prompt.press('Enter')
    await expect(prompt).toHaveValue('@' + emptyName)
    await expect(page.getByRole('list', { name: '限定的数据' })).toHaveCount(0)
    await expect(page.locator('.bubble.user')).toHaveCount(0)
  },
)
