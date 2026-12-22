import { readFile } from 'node:fs/promises'
import { Given, Then, When } from '@cucumber/cucumber'
import type { DataTable } from '@cucumber/cucumber'
import { expect, request, type APIRequestContext, type Locator } from '@playwright/test'
import { baseURL } from '../../test-env.ts'
import type { BiWorld } from '../support/world.ts'

const DATA_TIMEOUT = 20_000

const widget = (w: BiWorld, title: string): Locator =>
  w.page.getByRole('region', { name: title, exact: true })

const figure = (w: BiWorld, title: string): Locator => widget(w, title).locator('.kpi-value')

// ------------------------------------------------------------------ setup through the API

export async function signedIn(user: string): Promise<{ api: APIRequestContext; token: string }> {
  const api = await request.newContext({ baseURL })
  const res = await api.post(`/api/v1/dev/token/${encodeURIComponent(user)}`)
  expect(res.ok()).toBe(true)
  const { token } = (await res.json()) as { token: string }
  return { api, token }
}

export async function send<T>(
  api: APIRequestContext,
  token: string,
  method: 'get' | 'post' | 'put',
  path: string,
  data?: unknown,
): Promise<T> {
  const res = await api[method](path, {
    headers: { Authorization: `Bearer ${token}` },
    ...(data === undefined ? {} : { data }),
  })
  if (!res.ok())
    throw new Error(`${method.toUpperCase()} ${path}: ${res.status()} ${await res.text()}`)
  return (await res.json()) as T
}

interface View {
  id: string
  version: number
  draft: Record<string, unknown> & { widgets: unknown[] }
}

type Setup = <T>(method: 'get' | 'post' | 'put', path: string, data?: unknown) => Promise<T>

/** Creates, shares and publishes a dashboard with the given widgets and filters. */
async function share(
  user: string,
  title: string,
  filters: Record<string, unknown>,
  widgets: (call: Setup) => Promise<Record<string, unknown>[]>,
): Promise<void> {
  const { api, token } = await signedIn(user)
  const call: Setup = (method, path, data) => send(api, token, method, path, data)
  try {
    let view = await call<View>('post', '/api/v1/dashboards', { title })
    for (const w of await widgets(call)) {
      view = await call<View>('post', `/api/v1/dashboards/${view.id}/widgets`, w)
    }
    view = await call<View>('put', `/api/v1/dashboards/${view.id}?version=${view.version}`, {
      ...view.draft,
      filters,
    })
    view = await call<View>('put', `/api/v1/dashboards/${view.id}/visibility`, {
      visibility: 'TENANT',
    })
    await call('post', `/api/v1/dashboards/${view.id}/publish?version=${view.version}`)
  } finally {
    await api.dispose()
  }
}

Given(
  '{string} has shared a dashboard {string} filtered by {string} with the widgets:',
  async function (this: BiWorld, user: string, title: string, dimension: string, table: DataTable) {
    const filters = {
      time: { default: { relative: 'last_week' } },
      dimensions: [{ dimension, default: [] }],
    }
    await share(user, title, filters, async (call) => {
      const widgets: Record<string, unknown>[] = []
      for (const row of table.hashes()) {
        const made = await call<{ widget: Record<string, unknown> | null }>(
          'post',
          '/api/v1/dashboards/widgets/from-question',
          { question: row.question },
        )
        if (!made.widget) throw new Error(`The question was not understood: ${row.question}`)
        widgets.push({ ...made.widget, title: row.title })
      }
      return widgets
    })
  },
)

Given(
  '{string} has shared a dashboard {string} with daily GMV over the last days:',
  async function (this: BiWorld, user: string, title: string, table: DataTable) {
    await share(user, title, { dimensions: [] }, async () =>
      table.hashes().map((row) => ({
        id: 'new',
        kind: row.kind,
        title: row.title,
        query: {
          version: 'sq/1',
          metrics: [{ metric: 'gmv' }],
          dimensions: row.kind === 'line' ? [] : [{ dimension: 'area' }, { dimension: 'channel' }],
          time: { grain: 'day', range: { relative: 'last_n_days', n: Number(row.days) } },
        },
      })),
    )
  },
)

// ------------------------------------------------------------------ building in the UI

When(
  'I add the answer to a new dashboard {string} as the widget {string}',
  async function (this: BiWorld, dashboard: string, title: string) {
    const answer = this.page.getByRole('region', { name: '回答' }).last()
    await answer.getByRole('button', { name: '添加到看板' }).click({ timeout: 30_000 })
    const dialog = this.page.getByRole('dialog', { name: '添加到看板' })
    await dialog.getByRole('radio', { name: '新建看板' }).check()
    await dialog.getByLabel('新看板名称').fill(dashboard)
    await dialog.getByLabel('组件标题').fill(title)
    await dialog.getByRole('button', { name: '添加', exact: true }).click()
    await expect(dialog).toBeHidden()
  },
)

When('I open the dashboard from the answer', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '打开看板' }).last().click()
  await expect(this.page.getByRole('button', { name: '退出编辑' })).toBeVisible()
})

When('I start editing the dashboard', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '编辑', exact: true }).click()
  await expect(this.page.getByRole('button', { name: '退出编辑' })).toBeVisible()
})

When('I open the widget dialog', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '+ 添加组件' }).click()
  await expect(this.page.getByRole('dialog', { name: '添加组件' })).toBeVisible()
})

When('I describe the widget as {string}', async function (this: BiWorld, question: string) {
  const dialog = this.page.getByRole('dialog', { name: '添加组件' })
  await dialog.getByLabel('用一句话描述').fill(question)
  await dialog.getByRole('button', { name: '生成' }).click()
})

Then(
  'the widget dialog should say {string} and offer:',
  async function (this: BiWorld, reason: string, table: DataTable) {
    const notice = this.page.getByRole('dialog', { name: '添加组件' }).getByRole('status')
    await expect(notice).toContainText(reason)
    await expect(notice.getByRole('button')).toHaveText(table.raw().map((row) => row[0] ?? ''))
  },
)

When('I choose the widget question {string}', async function (this: BiWorld, question: string) {
  const dialog = this.page.getByRole('dialog', { name: '添加组件' })
  await dialog.getByRole('button', { name: question, exact: true }).click()
})

Then('the widget preview should show {string}', async function (this: BiWorld, text: string) {
  const preview = this.page
    .getByRole('dialog', { name: '添加组件' })
    .getByRole('region', { name: '预览' })
  await expect(preview.getByRole('table')).toContainText(text, { timeout: DATA_TIMEOUT })
})

When('I add a widget described as {string}', async function (this: BiWorld, question: string) {
  await this.page.getByRole('button', { name: '+ 添加组件' }).click()
  const dialog = this.page.getByRole('dialog', { name: '添加组件' })
  await dialog.getByLabel('用一句话描述').fill(question)
  await dialog.getByRole('button', { name: '生成' }).click()
  // The form is filled in and the preview has run before adding.
  await expect(dialog.getByLabel('标题', { exact: true })).toHaveValue(question)
  await expect(dialog.getByRole('region', { name: '预览' }).getByRole('table')).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
  await dialog.getByRole('button', { name: '添加', exact: true }).click()
  await expect(dialog).toBeHidden()
})

When(
  'I set the dashboard filters to time {string} and the dimension {string}',
  async function (this: BiWorld, time: string, dimension: string) {
    await this.page.getByRole('button', { name: '设置筛选器' }).click()
    const dialog = this.page.getByRole('dialog', { name: '设置筛选器' })
    await dialog.getByLabel('时间筛选器').selectOption({ label: `默认：${time}` })
    await dialog.getByLabel('添加维度筛选器').selectOption({ label: dimension })
    await expect(dialog.getByRole('button', { name: '移除' })).toHaveCount(1)
    await dialog.getByRole('button', { name: '确定' }).click()
    await expect(dialog).toBeHidden()
    const filters = this.page.getByRole('group', { name: '看板筛选' })
    await expect(filters.getByText(`${dimension}`, { exact: true })).toBeVisible()
  },
)

When('I share the dashboard with everyone and publish it', async function (this: BiWorld) {
  await this.page.getByRole('radio', { name: '全员可见' }).check()
  await this.page.getByRole('button', { name: '发布', exact: true }).click()
})

Then('the dashboard should be published', async function (this: BiWorld) {
  await expect(this.page.getByRole('status').filter({ hasText: '已发布。' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
  await expect(this.page.locator('.page-head')).toContainText('已发布')
  await expect(this.page.locator('.page-head')).toContainText('全员可见')
})

// ------------------------------------------------------------------ viewing

When('I open the dashboard {string}', async function (this: BiWorld, title: string) {
  await this.page
    .getByRole('table', { name: '看板列表' })
    .getByRole('button', { name: title, exact: true })
    .click()
  await expect(this.page.getByRole('heading', { level: 2, name: title })).toBeVisible()
})

Then(
  'the widget {string} should list {int} rows and scroll inside',
  async function (this: BiWorld, title: string, rows: number) {
    const details = widget(this, title).getByRole('group', { name: '结果明细，可滚动' })
    await expect(details.locator('tbody tr')).toHaveCount(rows, { timeout: DATA_TIMEOUT })
    expect(await details.evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(true)
  },
)

Then(
  'the widget {string} should note {string}',
  async function (this: BiWorld, title: string, note: string) {
    await expect(widget(this, title).getByRole('note')).toHaveText(note, { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the widget {string} should not say that rows are missing',
  async function (this: BiWorld, title: string) {
    await expect(
      widget(this, title)
        .getByText(/口径：/)
        .first(),
    ).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
    await expect(widget(this, title).getByText(/只显示前|仅显示前/)).toHaveCount(0)
  },
)

Then(
  'the CSV of the widget {string} should hold {int} rows',
  async function (this: BiWorld, title: string, rows: number) {
    await widget(this, title)
      .getByRole('button', { name: `${title}的更多操作` })
      .click()
    const download = this.page.waitForEvent('download')
    await this.page.getByRole('menuitem', { name: '导出 CSV' }).click()
    const csv = await readFile(await (await download).path(), 'utf8')
    expect(csv.trim().split('\n')).toHaveLength(rows + 1)
  },
)

Then('the widget {string} should show a figure', async function (this: BiWorld, title: string) {
  await expect(figure(this, title)).toHaveText(/\d/, { timeout: DATA_TIMEOUT })
})

Then(
  'the widget {string} should show {string} but not {string}',
  async function (this: BiWorld, title: string, shown: string, hidden: string) {
    const w = widget(this, title)
    await expect(w.getByRole('button', { name: shown, exact: true })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
    await expect(w.getByRole('button', { name: hidden, exact: true })).toHaveCount(0)
  },
)

Then(
  'the widget {string} should still show {string} and {string}',
  async function (this: BiWorld, title: string, a: string, b: string) {
    const w = widget(this, title)
    await expect(w.getByRole('button', { name: a, exact: true })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
    await expect(w.getByRole('button', { name: b, exact: true })).toBeVisible()
  },
)

Then(
  'the widget {string} should say {string}',
  async function (this: BiWorld, title: string, text: string) {
    await expect(widget(this, title).getByRole('alert')).toHaveText(text, {
      timeout: DATA_TIMEOUT,
    })
  },
)

Then('I should not be able to edit the dashboard', async function (this: BiWorld) {
  await expect(this.page.getByRole('button', { name: '刷新' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
})

Then('I should not be offered to create a dashboard', async function (this: BiWorld) {
  await expect(this.page.getByRole('heading', { level: 2, name: '看板' })).toBeVisible()
  await expect(this.page.getByRole('button', { name: '新建看板' })).toHaveCount(0)
})

// ------------------------------------------------------------------ filters and linkage

When('I note the figure of the widget {string}', async function (this: BiWorld, title: string) {
  await expect(figure(this, title)).toHaveText(/\d/, { timeout: DATA_TIMEOUT })
  this.notes.set(title, (await figure(this, title).textContent()) ?? '')
})

const noted = (w: BiWorld, title: string): string => {
  const v = w.notes.get(title)
  if (v === undefined) throw new Error(`No figure noted for ${title}`)
  return v
}

Then(
  'the figure of the widget {string} should differ from the noted one',
  async function (this: BiWorld, title: string) {
    await expect(figure(this, title)).toHaveText(/\d/, { timeout: DATA_TIMEOUT })
    await expect(figure(this, title)).not.toHaveText(noted(this, title), { timeout: DATA_TIMEOUT })
  },
)

Then(
  'the figure of the widget {string} should equal the noted one',
  async function (this: BiWorld, title: string) {
    await expect(figure(this, title)).toHaveText(noted(this, title), { timeout: DATA_TIMEOUT })
  },
)

When(
  'I filter {string} to {string}',
  async function (this: BiWorld, dimension: string, value: string) {
    const filters = this.page.getByRole('group', { name: '看板筛选' })
    await filters.locator('summary', { hasText: dimension }).click()
    await filters.getByRole('checkbox', { name: value }).check()
    await expect(filters.locator('summary', { hasText: dimension })).toContainText(value)
    await filters.locator('summary', { hasText: dimension }).click()
  },
)

When('I reset the dashboard filters', async function (this: BiWorld) {
  await this.page
    .getByRole('group', { name: '看板筛选' })
    .getByRole('button', { name: '恢复默认' })
    .click()
})

When(
  'I click {string} in the widget {string}',
  async function (this: BiWorld, value: string, title: string) {
    await widget(this, title)
      .getByRole('button', { name: value, exact: true })
      .click({ timeout: DATA_TIMEOUT })
  },
)

Then('the dashboard should be linked by {string}', async function (this: BiWorld, text: string) {
  await expect(
    this.page.getByRole('group', { name: '看板筛选' }).getByText(`联动：${text}`),
  ).toBeVisible()
})

When('I remove the linkage by {string}', async function (this: BiWorld, dimension: string) {
  await this.page.getByRole('button', { name: `取消联动${dimension}` }).click()
  await expect(this.page.getByText(/^联动：/)).toHaveCount(0)
})
