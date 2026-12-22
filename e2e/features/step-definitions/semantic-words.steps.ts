import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openTab } from './session.steps.ts'

const TIMEOUT = 30_000

const wordRow = (w: BiWorld, word: string) =>
  w.page
    .getByRole('table', { name: '在用的业务用词' })
    .getByRole('row')
    .filter({ has: w.page.getByRole('cell', { name: word, exact: true }) })

const ruleRow = (w: BiWorld, text: string) =>
  w.page.getByRole('table', { name: '使用说明' }).getByRole('row').filter({ hasText: text })

// 选完指标后仍会提示没读懂的词，避免悄悄丢掉条件。
When('I explain it by picking {string}', async function (this: BiWorld, metric: string) {
  await this.page
    .getByRole('region', { name: '需要澄清' })
    .last()
    .getByRole('button', { name: metric, exact: true })
    .click()
  await expect(this.page.locator('.turn').last()).toContainText('忽略它会影响结果', {
    timeout: TIMEOUT,
  })
})

// 建议由后台任务生成，每次重新打开页面查看。
When('the card {string} has been suggested', async function (this: BiWorld, title: string) {
  await expect(async () => {
    await this.page.goto('/')
    await openTab(this, '口径治理')
    await expect(this.page.getByRole('listitem', { name: title })).toBeVisible({ timeout: 2_000 })
  }).toPass({ timeout: TIMEOUT })
})

When('I confirm the word card {string}', async function (this: BiWorld, title: string) {
  const card = this.page.getByRole('listitem', { name: title }).first()
  const reason = card.getByLabel('确认理由')
  if (await reason.isVisible()) await reason.fill('业务方确认的叫法')
  await card.getByRole('button', { name: '确认生效' }).click()
  await expect(card).toContainText('状态：已生效', { timeout: TIMEOUT })
})

Then(
  'the word {string} should be in use for {string}',
  async function (this: BiWorld, word: string, meaning: string) {
    await expect(wordRow(this, word)).toContainText(meaning)
    await expect(wordRow(this, word)).toContainText('本租户')
  },
)

When('I take back the word {string}', async function (this: BiWorld, word: string) {
  await wordRow(this, word)
    .getByRole('button', { name: `撤销「${word}」` })
    .click()
  await expect(wordRow(this, word)).toHaveCount(0)
})

When(
  'I add the usage rule {string} at level {string} for the metric {string}',
  async function (this: BiWorld, text: string, level: string, metric: string) {
    await this.page.getByRole('button', { name: '新增说明' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新增使用说明' })
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog.getByRole('alert')).toHaveText('请填写说明内容')
    await dialog.getByLabel('说明内容').fill(text)
    await dialog.getByLabel('级别').selectOption({ label: level })
    await dialog.getByLabel('添加指标').selectOption({ label: metric })
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog).toBeHidden()
    await expect(ruleRow(this, text)).toContainText(metric)
  },
)

When(
  'I change the usage rule {string} to level {string}',
  async function (this: BiWorld, text: string, level: string) {
    await ruleRow(this, text)
      .getByRole('button', { name: `修改说明「${text}」` })
      .click()
    const dialog = this.page.getByRole('dialog', { name: '修改使用说明' })
    await dialog.getByLabel('级别').selectOption({ label: level })
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog).toBeHidden()
    await expect(ruleRow(this, text)).toContainText(level)
  },
)

When('I delete the usage rule {string}', async function (this: BiWorld, text: string) {
  await ruleRow(this, text)
    .getByRole('button', { name: `删除说明「${text}」` })
    .click()
  await expect(ruleRow(this, text)).toHaveCount(0)
})

Then('the answer should warn {string}', async function (this: BiWorld, text: string) {
  const answer = this.page.getByRole('region', { name: '回答' }).last()
  await expect(answer.getByRole('note').filter({ hasText: text })).toBeVisible({ timeout: TIMEOUT })
})

Then('I should be told {string} instead of a figure', async function (this: BiWorld, text: string) {
  const turn = this.page.locator('.turn').last()
  await expect(turn).toContainText(text, { timeout: TIMEOUT })
  await expect(turn.getByRole('region', { name: '回答' })).toHaveCount(0)
})
