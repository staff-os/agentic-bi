import { After, Given, Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

const files = [
  {
    key: 'rent_counter',
    name: '验收柜台租赁',
    csv: '日期,柜台,押金\n2026-12-08,一号柜,30\n2026-12-10,二号柜,12',
  },
  { key: 'rent_online', name: '验收线上租赁', csv: '日期,小程序,押金\n2026-12-09,借一借,500' },
]
const choiceApi = '/api/v1/semantic/dataset-choice'

Given(
  'two rental files that both hold {string} have been modeled',
  async function (this: BiWorld, metric: string) {
    const { api, token } = await signedIn('sam')
    try {
      for (const f of files) {
        const response = await api.post('/api/v1/datasources/upload', {
          headers: { Authorization: 'Bearer ' + token },
          multipart: {
            name: f.name,
            key: f.key,
            file: { name: 'data.csv', mimeType: 'text/csv', buffer: Buffer.from(f.csv) },
          },
        })
        expect(response.status()).toBe(201)
        this.notes.set(f.key, 'uploaded')
        const key = f.key + '_model'
        const view = await send<{ draft: Record<string, unknown>; version: number }>(
          api,
          token,
          'post',
          '/api/v1/datasets',
          { key, name: f.name, domain: 'trade', dataSource: f.key, table: 'uploaded_data' },
        )
        this.notes.set(f.key, 'modeled')
        const path = '/api/v1/datasets/' + key
        const updated = await send<{ version: number }>(
          api,
          token,
          'put',
          `${path}?version=${String(view.version)}`,
          {
            ...view.draft,
            grain: '每笔',
            metrics: [
              {
                key: f.key + '_deposit',
                name: `${f.name}·${metric}`,
                synonyms: [metric],
                description: '',
                aggregation: { function: 'SUM', field: 'field_3' },
                filters: [],
                additivity: 'ADDITIVE',
                unit: '元',
                format: 'number',
                polarity: 'HIGHER_BETTER',
              },
            ],
          },
        )
        await send(api, token, 'post', `${path}/publish?version=${String(updated.version)}`)
      }
    } finally {
      await api.dispose()
    }
  },
)

After({ tags: '@dataset-choice' }, async function (this: BiWorld) {
  const { api, token } = await signedIn('sam')
  const headers = { Authorization: 'Bearer ' + token }
  const admin = await signedIn('ada')
  try {
    for (const { key } of files) {
      if (this.notes.get(key) === 'modeled')
        expect((await api.delete(`/api/v1/datasets/${key}_model`, { headers })).ok()).toBe(true)
      if (this.notes.has(key))
        expect((await api.delete(`/api/v1/datasources/${key}`, { headers })).ok()).toBe(true)
    }
    const as = { Authorization: 'Bearer ' + admin.token }
    const now = (await (await admin.api.get(choiceApi, { headers: as })).json()) as {
      mode: string
      revision: number
    }
    if (now.mode !== 'SHADOW')
      await send(admin.api, admin.token, 'put', choiceApi, {
        mode: 'SHADOW',
        revision: now.revision,
      })
  } finally {
    await api.dispose()
    await admin.api.dispose()
  }
})

const panel = (w: BiWorld) => w.page.getByRole('region', { name: '自动选数据集', exact: true })

When('I set the dataset choice mode to {string}', async function (this: BiWorld, mode: string) {
  await panel(this).getByLabel('选数据集模式').selectOption({ label: mode })
  const apply = panel(this).getByRole('button', { name: '应用', exact: true })
  // 条件没有全部满足时，须先确认了解才能启用。
  await expect(apply).toBeDisabled()
  await panel(this)
    .getByLabel(/已了解还有 \d+ 项条件未满足/)
    .check()
  await apply.click()
})

Then('the dataset choice should need {string}', async function (this: BiWorld, name: string) {
  const conditions = panel(this).locator('details').filter({ hasText: '启用条件' })
  await conditions.locator('summary').click()
  const row = panel(this)
    .getByRole('table', { name: '自动选数据集的启用条件' })
    .getByRole('row')
    .filter({ hasText: name })
  await expect(row).toContainText('未满足，还差 59 次')
  const trigger = panel(this).getByRole('button', { name: '标记需要重新验证' })
  await trigger.click()
  const dialog = this.page.getByRole('dialog', { name: '标记为需要重新验证' })
  await expect(dialog).toContainText('之前的成绩和观察记录')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(trigger).toBeFocused()
})

Then('the dataset choice mode should be {string}', async function (this: BiWorld, mode: string) {
  await expect(panel(this)).toContainText(`当前：${mode}。`)
})

Then('I should not be able to change the dataset choice mode', async function (this: BiWorld) {
  await expect(panel(this)).toContainText('模式由租户管理员调整')
  await expect(panel(this).getByRole('button')).toHaveCount(0)
})

Then(
  'I should be asked to choose between {string} and {string}',
  async function (this: BiWorld, first: string, second: string) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    for (const name of [first, second])
      await expect(card.getByRole('button', { name, exact: true })).toBeVisible({ timeout: 15_000 })
  },
)

When('I choose the dataset {string}', async function (this: BiWorld, name: string) {
  await this.page
    .getByRole('region', { name: '需要澄清' })
    .last()
    .getByRole('button', { name, exact: true })
    .click()
})

When('I switch the answer to the dataset {string}', async function (this: BiWorld, name: string) {
  await this.page
    .locator('.turn')
    .last()
    .getByRole('button', { name: `换成「${name}」` })
    .click()
})

Then(
  'the answer should use the dataset {string} and show {int}',
  async function (this: BiWorld, name: string, value: number) {
    const answer = this.page.locator('.turn').last().getByRole('region', { name: '回答' })
    await expect(answer).toContainText(`这次用的是「${name}」`, { timeout: 15_000 })
    await expect(answer).toContainText(String(value))
  },
)
