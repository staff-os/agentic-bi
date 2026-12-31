import { Given, When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import { signedIn, send } from './dashboard.steps.ts'
import { useTheme } from './session.steps.ts'
import type { BiWorld } from '../support/world.ts'

const root = '/api/v1/ontology'
const pilots = root + '/explore/pilots'
type Actor = Awaited<ReturnType<typeof signedIn>>

// 同一份冻结快照发布成两份语义模型。回款发生在转区日当天，验证新片区的有效期下界。
async function datasets({ api, token }: Actor) {
  const csv =
    '回款日期,客户编码,回款金额,生效日期,结束日期,归属片区\n2026-01-20,C7,100,2026-01-01,2026-02-01,华东\n2026-02-01,C7,200,2026-02-01,2027-01-01,华南\n'
  const response = await api.post('/api/v1/datasources/upload', {
    headers: { Authorization: 'Bearer ' + token },
    multipart: {
      key: 'receipt_rows',
      name: '回款归属样本',
      file: { name: 'receipts.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) },
    },
  })
  expect(response.status()).toBe(201)
  for (const key of ['receipt_details', 'receipt_history']) {
    const fact = key === 'receipt_details'
    const { draft } = await send<{ draft: Record<string, unknown> }>(
      api,
      token,
      'post',
      '/api/v1/datasets',
      {
        key,
        name: fact ? '客户回款明细' : '客户归属历史',
        domain: 'trade',
        dataSource: 'receipt_rows',
        table: 'uploaded_data',
      },
    )
    const metrics = fact
      ? [
          {
            key: 'receipt_amount',
            name: '验收回款金额',
            aggregation: { function: 'SUM', field: 'field_3' },
            additivity: 'ADDITIVE',
            unit: '万元',
            format: 'number',
            polarity: 'HIGHER_BETTER',
          },
        ]
      : []
    const path = '/api/v1/datasets/' + key
    const updated = await send<{ version: number }>(api, token, 'put', path + '?version=0', {
      ...draft,
      timeField: fact ? 'field_1' : 'field_4',
      grain: fact ? '每笔回款' : '客户版本',
      metrics,
    })
    await send(api, token, 'post', path + '/publish?version=' + String(updated.version))
  }
}

async function publish(
  actor: Actor,
  admin: Actor,
  dataset: string,
  label: string,
  bindings: Record<string, unknown>,
) {
  const { id } = await send<{ id: string }>(actor.api, actor.token, 'post', root + '/drafts', {
    definition: {
      id: '',
      revision: 0,
      kind: 'OBJECT',
      key: dataset,
      label,
      domain: 'trade',
      stewardRef: 'sam',
      dataset,
      grain: label,
      profile: {
        namespace: 'sales',
        timeRole: '回款日期',
        calendar: 'natural',
        zone: 'Asia/Shanghai',
        currency: 'CNY',
      },
      ...bindings,
    },
  })
  let rev = 0
  for (const action of ['validate', 'submit', 'review', 'publish']) {
    const who = rev < 2 ? actor : admin
    await send(who.api, who.token, 'post', root + '/bundles/' + id + '/' + action, {
      expectedRev: ++rev,
      approved: true,
    })
  }
  return { id, kind: 'OBJECT', revision: 1 }
}

async function uniqueRequest(actor: Actor, path: string, data: unknown) {
  const response = await actor.api.post(path, {
    headers: { Authorization: 'Bearer ' + actor.token, 'Idempotency-Key': crypto.randomUUID() },
    data,
  })
  expect(response.ok(), await response.text()).toBe(true)
  return (await response.json()) as { id: string }
}

async function certify(steward: Actor, admin: Actor) {
  const source = await publish(steward, admin, 'receipt_details', '回款记录', {
    identityFields: ['field_2', 'field_1'],
    metricRefs: ['receipt_amount'],
  })
  const target = await publish(steward, admin, 'receipt_history', '归属记录', {
    identityFields: ['field_2', 'field_4'],
    properties: [{ id: 'area', field: 'field_6', semanticType: 'DIMENSION', role: '归属片区' }],
  })
  const members = []
  for (const mode of ['AT_EVENT', 'AS_OF']) {
    const event = mode === 'AT_EVENT'
    const { id } = await send<{ id: string }>(
      steward.api,
      steward.token,
      'post',
      root + '/drafts',
      {
        definition: {
          id: '',
          revision: 0,
          kind: 'RELATION',
          key: event ? 'assigned_then' : 'assigned_day',
          label: event ? '回款时片区' : '观察日片区',
          domain: 'trade',
          stewardRef: 'sam',
          relation: {
            source,
            target,
            cardinality: 'MANY_TO_ONE',
            optional: false,
            keyPairs: [{ from: 'field_2', to: 'field_2' }],
            timeBinding: {
              mode,
              factTime: event ? 'field_1' : null,
              validFrom: 'field_4',
              validTo: 'field_5',
              zone: 'Asia/Shanghai',
              precision: 'DATE',
            },
          },
        },
      },
    )
    members.push({ id, expectedRev: 1 })
  }
  const release = await uniqueRequest(steward, root + '/bundles', {
    members,
    refreshReferences: false,
  })
  const path = root + '/releases/' + release.id
  const validation = await uniqueRequest(admin, path + '/validate', {
    expectedRev: 1,
    mode: 'DATA',
    observed: '2026-02-28',
  })
  await expect
    .poll(
      async () => {
        const run = await send<{ state: string }>(
          admin.api,
          admin.token,
          'get',
          root + '/validations/' + validation.id,
        )
        return run.state
      },
      { timeout: 25000 },
    )
    .toBe('REVIEWABLE')
  let rev = 3
  for (const action of ['SUBMIT', 'APPROVE', 'PUBLISH']) {
    const who = rev === 3 ? steward : admin
    await send(who.api, who.token, 'post', path + '/decide', { expectedRev: rev++, action })
  }
}

Given(
  'I have a certified two-period receipt history in business chat',
  async function (this: BiWorld) {
    const steward = await signedIn('sam')
    const admin = await signedIn('ada')
    try {
      await datasets(steward)
      await certify(steward, admin)
      const previous = await send<Record<string, unknown>>(admin.api, admin.token, 'get', pilots)
      this.notes.set('pilot-original', JSON.stringify(previous))
      await send(admin.api, admin.token, 'put', pilots, {
        ...previous,
        businessChatMode: 'ACTIVE',
        temporal: true,
        multiFact: true,
      })
    } finally {
      await steward.api.dispose()
      await admin.api.dispose()
    }
  },
)

Then('both historical assignments are offered without querying', async function (this: BiWorld) {
  const card = this.page.getByRole('region', { name: '补充查询条件' })
  await expect(card.getByRole('button', { name: /按发生时归属/ })).toBeVisible({ timeout: 20000 })
  await expect(card.getByRole('button', { name: /按指定日期归属/ })).toBeVisible()
  await expect(this.page.getByRole('table', { name: '查询结果' })).toHaveCount(0)
  await this.page.screenshot({
    path: 'cucumber-report/business-chat-choices.png',
    animations: 'disabled',
  })
})

When('I confirm the receipt preview on a narrow screen', async function (this: BiWorld) {
  const page = this.page
  const preview = page.getByRole('region', { name: '核对查询条件' })
  await expect(preview).toContainText('2026-01-01 至 2026-02-28', { timeout: 20000 })
  await expect(preview).toContainText('回款时片区')
  await expect(page.getByRole('table', { name: '查询结果' })).toHaveCount(0)
  await useTheme(page, 'dark')
  await page.setViewportSize({ width: 390, height: 844 })
  expect(await preview.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await page.screenshot({
    path: 'cucumber-report/business-chat-narrow.png',
    animations: 'disabled',
  })
  await preview.getByRole('button', { name: '确认取数', exact: true }).click()
  await page.setViewportSize({ width: 1440, height: 960 })
})

Then('the receipt amounts follow the move across regions', async function (this: BiWorld) {
  const page = this.page
  const table = page.getByRole('table', { name: '查询结果' })
  await expect(table.locator('tbody tr')).toHaveCount(2, { timeout: 20000 })
  for (const [label, value] of [
    ['华东', 100],
    ['华南', 200],
  ] as const) {
    const row = table.getByRole('row').filter({ hasText: label })
    await expect(row.locator('td').last()).toHaveText(
      new RegExp('^' + String(value) + '(?:\\.0+)?(?:万元)?$'),
    )
  }
  await expect(
    page.getByRole('button', { name: '确认取数', exact: true }).and(page.locator(':enabled')),
  ).toHaveCount(0)
  await page.screenshot({
    path: 'cucumber-report/business-chat-answer.png',
    animations: 'disabled',
  })
})

When('I pick the observation date on the new assignment card', async function (this: BiWorld) {
  const page = this.page
  const firstPreview = page.getByRole('region', { name: '核对查询条件' }).first()
  await expect(firstPreview.getByRole('button', { name: '确认取数' })).toHaveCount(0)
  const latest = page.locator('.turn').last()
  await latest.getByRole('button', { name: /按指定日期归属/ }).click({ timeout: 20000 })
  const input = latest.getByLabel('观察日期', { exact: true })
  await expect(input).toBeVisible({ timeout: 20000 })
  await expect(latest.getByRole('button', { name: '核对日期' })).toBeDisabled()
  await input.fill('2026-02-28')
  await latest.getByRole('button', { name: '核对日期' }).click()
  const preview = latest.getByRole('region', { name: '核对查询条件' })
  await expect(preview).toContainText('2026-01-01 至 2026-02-28', { timeout: 20000 })
  await expect(preview).toContainText('按 2026-02-28 的归属')
  await expect(firstPreview.getByRole('button', { name: '确认取数' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认取数', exact: true })).toHaveCount(1)
  await expect(latest.getByRole('table', { name: '查询结果' })).toHaveCount(0)
  await preview.getByRole('button', { name: '确认取数', exact: true }).click()
})

Then(
  'the observation date combines both receipts in the new region',
  async function (this: BiWorld) {
    const page = this.page
    const table = page.locator('.turn').last().getByRole('table', { name: '查询结果' })
    await expect(table.locator('tbody tr')).toHaveCount(1, { timeout: 20000 })
    await expect(table.getByRole('cell', { name: '华南', exact: true })).toBeVisible()
    await expect(table.locator('tbody td').last()).toHaveText(/^300(?:\.0+)?(?:万元)?$/)
    await expect(page.getByRole('button', { name: '确认取数', exact: true })).toHaveCount(0)
    await page.screenshot({
      path: 'cucumber-report/business-chat-observation.png',
      animations: 'disabled',
    })
  },
)
