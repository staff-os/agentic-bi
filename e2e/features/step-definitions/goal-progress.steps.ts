import { randomUUID } from 'node:crypto'
import { Given, Then, When } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signedIn } from './dashboard.steps.ts'
import { useTheme } from './session.steps.ts'

type Client = Awaited<ReturnType<typeof signedIn>>
type Plan = { planId: string; lockRev: number; headEvent: number }
function note(w: BiWorld, key: string) {
  const value = w.notes.get(key)
  if (!value) throw new Error('Missing ' + key)
  return value
}
const endpoint = '/api/v1/goals/plans'
const card = (p: Page) => p.getByRole('region', { name: '经营目标核对' })
const latest = (p: Page) => card(p).getByRole('region', { name: '现行计划' })
const target = '1,200,000.00'
const headers = (c: Client) => ({
  Authorization: 'Bearer ' + c.token,
  'Idempotency-Key': randomUUID(),
})

async function write<T>(c: Client, url: string, data: unknown, method = 'POST'): Promise<T> {
  const res = await c.api.fetch(url, { method, headers: headers(c), data })
  expect(res.ok(), url + ' returned ' + res.status()).toBe(true)
  return res.json() as Promise<T>
}
async function grant(admin: Client, plan: Plan, alice: boolean) {
  const list = [
    { principalType: 'USER', principalId: 'ada', orgId: '*', permission: 'MANAGE' },
    { principalType: 'USER', principalId: 'sam', orgId: '*', permission: 'MANAGE' },
  ]
  if (alice)
    list.push({ principalType: 'USER', principalId: 'alice', orgId: '华东', permission: 'READ' })
  return write<Plan>(
    admin,
    endpoint + '/' + plan.planId + '/grants',
    { expectedRev: plan.lockRev, grants: list },
    'PUT',
  )
}
async function current(admin: Client, id: string) {
  const res = await admin.api.get(endpoint, { headers: headers(admin) })
  expect(res.ok()).toBe(true)
  const result = ((await res.json()) as Plan[]).find((p) => p.planId === id)
  if (!result) throw new Error('Missing plan')
  return result
}
async function publish(admin: Client, author: Client, p: Plan, amount: string) {
  const base = endpoint + '/' + p.planId
  const lines = {
    name: 'amount.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('orgCode,parentCode,amount\n华东,,' + amount + '\n'),
  }
  const preview = await author.api.post(base + '/imports/preview', {
    headers: headers(author),
    multipart: { lines },
  })
  expect(preview.ok()).toBe(true)
  const { previewId } = (await preview.json()) as { previewId: string }
  const request = {
    name: 'request.json',
    mimeType: 'application/json',
    buffer: Buffer.from(
      JSON.stringify({
        expectedRev: p.lockRev,
        expectedHead: p.headEvent,
        previewId,
        reason: '月度计划',
        sourceBatch: 'finance-' + p.lockRev,
      }),
    ),
  }
  const draft = await author.api.post(base + '/revisions', {
    headers: headers(author),
    multipart: { lines, request },
  })
  expect(draft.status()).toBe(201)
  const { revision } = (await draft.json()) as { revision: number }
  const path = base + '/revisions/' + revision + '/'
  await write(author, path + 'submit', { expectedRev: 1, expectedHead: p.headEvent })
  await write(admin, path + 'approve', { expectedRev: 2, expectedHead: p.headEvent })
  await write(admin, path + 'publish', { expectedRev: 3, expectedHead: p.headEvent })
  return current(admin, p.planId)
}
Given(
  'two November regional plans have been independently published',
  async function (this: BiWorld) {
    const admin = await signedIn('ada'),
      author = await signedIn('sam')
    try {
      const plan = await write<Plan>(admin, endpoint, {
        month: '2026-11',
        metricKey: 'gmv',
        orgDimension: 'area',
      })
      const first = await publish(admin, author, await grant(admin, plan, true), '1000000')
      const second = await publish(admin, author, first, '1200000')
      expect(second.headEvent).toBe(2)
      this.notes.set('regionalGoal', second.planId)
    } finally {
      await Promise.all([admin.api.dispose(), author.api.dispose()])
    }
  },
)
Then('I can inspect the current regional target on both themes', async function (this: BiWorld) {
  const p = this.page
  await expect(latest(p)).toContainText(target)
  await expect(latest(p)).toContainText('现行计划 · v2')
  await card(p)
    .getByText(/核对依据 · 实绩截至 2026-11-30/)
    .click()
  await expect(card(p)).toContainText('gmv@v2')
  const actual = await latest(p).locator('dd').nth(1).innerText()
  expect(actual).toMatch(/[0-9]/)
  this.notes.set('goalActual', actual)
  for (const theme of ['light', 'dark']) {
    await useTheme(p, theme)
    await expect(latest(p)).toContainText(target)
    expect(await card(p).evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await card(p).screenshot({ path: 'cucumber-report/goal-progress-' + theme + '.png' })
  }
})
When('I pin this goal to a new dashboard', async function (this: BiWorld) {
  const p = this.page
  await card(p).getByRole('button', { name: '添加到看板' }).click()
  const dialog = p.getByRole('dialog', { name: '添加经营目标进度' })
  await dialog.getByLabel('目标看板').selectOption({ label: '新建看板' })
  await dialog.getByLabel('看板名称').fill('华东目标跟踪')
  await dialog.getByRole('button', { name: '加入草稿' }).click()
  await expect(card(p).getByText('已加入草稿')).toBeVisible()
})
Then('the dashboard recomputes the current target', async function (this: BiWorld) {
  await expect(card(this.page)).toContainText('按查看人重新取数')
  await expect(latest(this.page)).toContainText(target)
  await expect(latest(this.page)).toContainText(note(this, 'goalActual'))
})
When('the administrator revokes my regional plan access', async function (this: BiWorld) {
  const admin = await signedIn('ada')
  try {
    await grant(admin, await current(admin, note(this, 'regionalGoal')), false)
  } finally {
    await admin.api.dispose()
  }
})
Then('the goal card hides the figures on the next check', async function (this: BiWorld) {
  const region = card(this.page)
  await region.getByRole('button', { name: '重新核对' }).click()
  await expect(region).toContainText('目标进度不可用')
  await expect(region).not.toContainText(target)
  await expect(region).not.toContainText(note(this, 'goalActual'))
})
