import { Then, When, type DataTable } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const ANSWER_TIMEOUT = 30_000

// 追问气泡先于回答出现，限定最新一轮可避免误操作上一轮的反馈按钮。
const lastAnswer = (w: BiWorld) =>
  w.page.locator('.turn').last().getByRole('region', { name: '回答' }).last()

async function waitForAnswer(w: BiWorld, bubbles: number) {
  await expect(w.page.locator('.bubble.user')).toHaveCount(bubbles)
  // The newest question's turn has an answer in it.
  await expect(
    w.page.locator('.turn').last().getByRole('region', { name: '回答' }).first(),
  ).toBeVisible({ timeout: ANSWER_TIMEOUT })
}

Then(
  'the answer should say it kept {string} from the previous question',
  async function (this: BiWorld, kept: string) {
    await expect(lastAnswer(this).locator('.follow-up')).toContainText(`沿用上一问：${kept}`, {
      timeout: ANSWER_TIMEOUT,
    })
  },
)

Then('the answer should be understood as {string}', async function (this: BiWorld, label: string) {
  await expect(
    lastAnswer(this).getByRole('list', { name: '理解为' }).getByRole('listitem').filter({
      hasText: label,
    }),
  ).toBeVisible({ timeout: ANSWER_TIMEOUT })
})

Then(
  'the answer should not be understood as {string}',
  async function (this: BiWorld, label: string) {
    await expect(
      lastAnswer(this).getByRole('list', { name: '理解为' }).getByRole('listitem').filter({
        hasText: label,
      }),
    ).toHaveCount(0)
  },
)

Then('the answer should have {int} rows', async function (this: BiWorld, n: number) {
  await expect(
    lastAnswer(this).getByRole('table', { name: '查询结果' }).locator('tbody tr'),
  ).toHaveCount(n)
})

Then('the answer should mention {string}', async function (this: BiWorld, text: string) {
  await expect(lastAnswer(this)).toContainText(text, { timeout: ANSWER_TIMEOUT })
})

When('I ask that again without the previous question', async function (this: BiWorld) {
  const bubbles = await this.page.locator('.bubble.user').count()
  await lastAnswer(this).getByRole('button', { name: '不沿用上文' }).click()
  await expect(this.page.locator('.bubble.user')).toHaveCount(bubbles + 1)
  await expect(this.page.locator('.bubble.user').last()).toContainText('（不沿用上文）')
})

Then('I should be asked which metric I mean', async function (this: BiWorld) {
  await expect(
    this.page.getByRole('region', { name: '需要澄清' }).last().getByText('哪个指标'),
  ).toBeVisible({ timeout: ANSWER_TIMEOUT })
})

Then(
  'I can revise {string} without overwriting my draft or requesting numbers',
  async function (this: BiWorld, question: string) {
    const page = this.page
    const card = page.locator('.turn').last().getByRole('region', { name: '需要澄清' })
    await expect(card).toContainText('不能省略', { timeout: ANSWER_TIMEOUT })
    await expect(card.getByRole('button')).toHaveText(['编辑原问题'])
    const edit = card.getByRole('button', { name: '编辑原问题' })
    const input = page.getByRole('textbox', { name: '问题', exact: true })
    await expect(input).toHaveValue('')
    const turns = await page.locator('.bubble.user').count()
    const requests: string[] = []
    const track = (request: import('@playwright/test').Request) => {
      if (request.method() === 'POST' && new URL(request.url()).pathname.endsWith('/messages')) {
        requests.push(request.method())
      }
    }
    page.on('request', track)
    try {
      await input.fill('另一条待核实的问题')
      await edit.click()
      await expect(input).toHaveValue('另一条待核实的问题')
      await expect(page.getByText(/输入框里还有草稿/)).toBeVisible()
      await input.clear()
      await edit.click()
      await expect(input).toHaveValue(question)
      await expect(input).toBeFocused()
      await expect(page.locator('.bubble.user')).toHaveCount(turns)
      await expect(lastAnswer(this)).toHaveCount(0)
      expect(requests).toEqual([])
    } finally {
      page.off('request', track)
    }
  },
)

Then(
  'I should be told {string} and offered:',
  async function (this: BiWorld, reason: string, table: DataTable) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText(reason, { timeout: ANSWER_TIMEOUT })
    await expect(card.getByRole('button')).toHaveText(table.raw().map((r) => r[0] ?? ''))
  },
)

When('I pick {string}', async function (this: BiWorld, option: string) {
  const bubbles = await this.page.locator('.bubble.user').count()
  await this.page
    .getByRole('region', { name: '需要澄清' })
    .last()
    .getByRole('button', { name: option, exact: true })
    .click()
  await expect(this.page.locator('.bubble.user').last()).toContainText(`（选择：${option}）`)
  await waitForAnswer(this, bubbles + 1)
})

When('I click the suggested follow-up {string}', async function (this: BiWorld, q: string) {
  const answer = lastAnswer(this)
  await expect(answer).toBeVisible({ timeout: ANSWER_TIMEOUT })
  const bubbles = await this.page.locator('.bubble.user').count()
  await answer.getByRole('group', { name: '你还可以问' }).getByRole('button', { name: q }).click()
  await waitForAnswer(this, bubbles + 1)
})

When('I remove the condition {string}', async function (this: BiWorld, label: string) {
  const bubbles = await this.page.locator('.bubble.user').count()
  await lastAnswer(this)
    .getByRole('button', { name: `去掉「${label}」` })
    .click()
  await waitForAnswer(this, bubbles + 1)
})

When("I save the answer's question", async function (this: BiWorld) {
  const answer = lastAnswer(this)
  await expect(answer.getByRole('button', { name: '☆ 收藏' })).toBeVisible({
    timeout: ANSWER_TIMEOUT,
  })
  await answer.getByRole('button', { name: '☆ 收藏' }).click()
})

Then('I should be told it was saved as {string}', async function (this: BiWorld, q: string) {
  await expect(lastAnswer(this).getByRole('status')).toContainText(`已加入常用问题：${q}`)
  await expect(lastAnswer(this).getByRole('button', { name: '★ 已收藏' })).toBeDisabled()
})

When('I start a new conversation', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '新建任务' }).click()
})

Then('I should see {string} among my saved questions', async function (this: BiWorld, q: string) {
  await expect(
    this.page.getByRole('group', { name: '我的常用问题' }).getByRole('button', { name: q }),
  ).toBeVisible()
})

When('I ask my saved question {string}', async function (this: BiWorld, q: string) {
  await this.page
    .getByRole('group', { name: '我的常用问题' })
    .getByRole('button', { name: q })
    .click()
  await waitForAnswer(this, 1)
})

When(
  'I rate the answer down because {string} with {string}',
  async function (this: BiWorld, reason: string, comment: string) {
    const answer = lastAnswer(this)
    await answer.getByRole('button', { name: '回答有问题' }).click()
    const form = answer.getByRole('form', { name: '反馈问题' })
    await form.getByRole('radio', { name: reason }).check()
    await form.getByLabel('补充说明（选填）').fill(comment)
    await form.getByRole('button', { name: '提交' }).click()
  },
)

When('I open the feedback form on the answer', async function (this: BiWorld) {
  await lastAnswer(this).getByRole('button', { name: '回答有问题' }).click()
  await expect(lastAnswer(this).getByRole('form', { name: '反馈问题' })).toBeVisible()
})

Then('I should be thanked for the feedback', async function (this: BiWorld) {
  await expect(lastAnswer(this).getByRole('status').filter({ hasText: '已收到反馈' })).toBeVisible()
})

Then(
  'I should see feedback from {string} on {string} because {string}',
  async function (this: BiWorld, user: string, q: string, reason: string) {
    const row = this.page
      .getByRole('table', { name: '问数反馈' })
      .getByRole('row')
      .filter({ hasText: user })
      .filter({ hasText: q })
      .first()
    await expect(row).toBeVisible()
    await expect(row).toContainText(reason)
  },
)

When('I reproduce the question {string}', async function (this: BiWorld, q: string) {
  await this.page
    .getByRole('button', { name: `复现「${q}」` })
    .first()
    .click()
  await waitForAnswer(this, 1)
})
