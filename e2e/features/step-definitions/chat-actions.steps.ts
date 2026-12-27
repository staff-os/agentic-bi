import { readFile } from 'node:fs/promises'
import { Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { latestAnswer as answer } from './chat.steps.ts'

const ACTION_TIMEOUT = 20_000

const alertDialog = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: '新建告警' })
const leftOut = (w: BiWorld): Locator =>
  alertDialog(w).getByRole('note', { name: '没有带入的条件' })
const searchBox = (w: BiWorld): Locator => w.page.getByRole('searchbox', { name: '搜索会话' })
const clearSearch = (w: BiWorld): Locator =>
  w.page.getByRole('button', { name: '清空会话搜索', exact: true })
const phoneDrawer = (w: BiWorld): Locator => w.page.getByRole('dialog', { name: '工作区导航' })
/** The line under the search box: what the search found. */
const searchState = (w: BiWorld): Locator =>
  w.page.getByRole('complementary', { name: '我的' }).getByRole('status')
const history = (w: BiWorld): Locator => w.page.getByRole('navigation', { name: '会话列表' })

// ------------------------------------------------------------------ alerts from answers

When('I set an alert from the answer', async function (this: BiWorld) {
  await answer(this).getByRole('button', { name: '设为告警' }).click()
  await expect(alertDialog(this)).toBeVisible({ timeout: ACTION_TIMEOUT })
})

Then(
  'the alert dialog should be limited to {string} {string} and split by {string}',
  async function (this: BiWorld, dimension: string, value: string, split: string) {
    const dialog = alertDialog(this)
    await expect(dialog.getByLabel('拆分维度').locator('option:checked')).toHaveText(split)
    await expect(dialog.getByLabel(`${dimension}的取值`)).toHaveValues([value])
  },
)

Then('the alert dialog should carry over everything', async function (this: BiWorld) {
  await expect(leftOut(this)).toHaveCount(0)
})

Then('the alert dialog should say it leaves out:', async function (this: BiWorld, table) {
  const items = (table.raw() as string[][]).map((r) => r[0] ?? '')
  await expect(leftOut(this).getByRole('listitem')).toHaveCount(items.length)
  for (const item of items) await expect(leftOut(this)).toContainText(item)
})

Then(
  'saving the alert should be blocked with {string}',
  async function (this: BiWorld, reason: string) {
    const dialog = alertDialog(this)
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await expect(dialog.getByRole('alert')).toContainText(reason, { timeout: ACTION_TIMEOUT })
    await expect(dialog).toBeVisible()
  },
)

When('I name the alert {string}', async function (this: BiWorld, name: string) {
  await alertDialog(this).getByLabel('名称').fill(name)
})

Then(
  'the answer should say the alert {string} was created',
  async function (this: BiWorld, name: string) {
    await expect(
      answer(this)
        .getByRole('status')
        .filter({ hasText: `已新建告警「${name}」` }),
    ).toBeVisible()
  },
)

When("I follow the answer's new alert", async function (this: BiWorld) {
  await answer(this).getByRole('button', { name: '查看告警' }).click()
  await expect(this.page.getByRole('table', { name: '告警' })).toBeVisible({
    timeout: ACTION_TIMEOUT,
  })
})

Then('the answer should not offer an alert', async function (this: BiWorld) {
  // The other actions are there, so the missing one is not just late.
  await expect(answer(this).getByRole('button', { name: '复制' })).toBeVisible()
  await expect(answer(this).getByRole('button', { name: '设为告警' })).toHaveCount(0)
})

// ------------------------------------------------------------------ report files

When('I download the report', async function (this: BiWorld) {
  const saved = this.page.waitForEvent('download')
  await this.page
    .getByRole('region', { name: '分析报告' })
    .last()
    .getByRole('button', { name: '下载报告' })
    .click()
  const download = await saved
  this.notes.set('download', download.suggestedFilename())
  this.notes.set('file', await readFile(await download.path(), 'utf8'))
})

Then('the file should contain:', function (this: BiWorld, table) {
  const text = this.notes.get('file') ?? ''
  for (const [part] of table.raw() as string[][]) expect(text).toContain(part ?? '')
})

Then('the file should contain SQL', function (this: BiWorld) {
  expect(this.notes.get('file')).toMatch(/```sql\s+(WITH|SELECT)/)
})

Then('the file should not contain SQL', function (this: BiWorld) {
  expect(this.notes.get('file')).not.toMatch(/\bselect\b|sql|\bfct_/i)
})

// ------------------------------------------------------------------ finding conversations

When('I search my conversations for {string}', async function (this: BiWorld, text: string) {
  await searchBox(this).fill(text)
  await expect(searchState(this)).toHaveText(/^(找到|没有找到|只显示)/, { timeout: ACTION_TIMEOUT })
})

Then('no conversation should be found', async function (this: BiWorld) {
  await expect(searchState(this)).toHaveText('没有找到相关会话')
  await expect(history(this).locator('button.session')).toHaveCount(0)
})

When(
  'I open the conversation {string} from the results',
  async function (this: BiWorld, title: string) {
    await history(this).locator('button.session', { hasText: title }).click()
  },
)

Then(
  'the conversation should be open with the question {string}',
  async function (this: BiWorld, question: string) {
    await expect(this.page.locator('.bubble.user', { hasText: question })).toBeVisible({
      timeout: ACTION_TIMEOUT,
    })
  },
)

When('I clear the conversation search', async function (this: BiWorld) {
  await searchBox(this).press('Escape')
  await expect(searchBox(this)).toHaveValue('')
})

Then('the conversation search should say nothing', async function (this: BiWorld) {
  await expect(searchState(this)).toHaveText('')
})

When('I click the clear conversation search button', async function (this: BiWorld) {
  await clearSearch(this).click()
})

Then(
  'the empty search should have focus with {string} still selected',
  async function (this: BiWorld, title: string) {
    await expect(searchBox(this)).toHaveValue('')
    await expect(searchBox(this)).toBeFocused()
    await expect(clearSearch(this)).toHaveCount(0)
    await expect(searchState(this)).toHaveText('')
    await expect(history(this).locator('button.session[aria-current="true"]')).toHaveText(title)
  },
)

When('I open the phone navigation drawer', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: /^打开导航/ }).click()
  await expect(phoneDrawer(this)).toBeVisible()
})

Then('the phone navigation drawer should be closed', async function (this: BiWorld) {
  await expect(phoneDrawer(this)).toBeHidden()
})

When('I use the landscape phone layout', async function (this: BiWorld) {
  await this.page.setViewportSize({ width: 667, height: 375 })
})

When('I scroll to the messages button in the drawer', async function (this: BiWorld) {
  const messages = phoneDrawer(this).getByRole('button', { name: /^消息/ })
  await messages.scrollIntoViewIfNeeded()
  await expect(messages).toBeInViewport({ ratio: 1 })
})
