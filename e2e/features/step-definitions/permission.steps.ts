import { After, Then, When } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn, openBoardMenu } from './dashboard.steps.ts'
import { orgNav } from './session.steps.ts'

const DATA_TIMEOUT = 20_000

interface Policy {
  rowsEnabled: boolean
  unmatched: string
  rules: unknown[]
  columns: unknown[]
}

/** Puts permissions back as the demo starts: no groups, grants, dataset rules or masks. */
After({ tags: '@permissions' }, async function () {
  const { api, token } = await signedIn('ada')
  try {
    const groups = await send<{ id: string }[]>(api, token, 'get', '/api/v1/permissions/groups')
    for (const g of groups) {
      const res = await api.delete(`/api/v1/permissions/groups/${g.id}`, {
        headers: { Authorization: `Bearer ${token}` },
      })
      expect(res.ok()).toBe(true)
    }
    const users = await send<{ userId: string; grantAttrs: object; grantClearance: unknown }[]>(
      api,
      token,
      'get',
      '/api/v1/permissions/users',
    )
    for (const u of users) {
      if (Object.keys(u.grantAttrs).length === 0 && u.grantClearance === null) continue
      await send(api, token, 'put', `/api/v1/permissions/users/${u.userId}/grant`, { attrs: {} })
    }
    const exporting = await send<{ version: number; restricted: boolean }>(
      api,
      token,
      'get',
      '/api/v1/permissions/export',
    )
    if (exporting.restricted) {
      const path = `/api/v1/permissions/export?version=${exporting.version}`
      await send(api, token, 'put', path, { restricted: false })
    }
    const datasets = await send<{ key: string }[]>(
      api,
      token,
      'get',
      '/api/v1/permissions/datasets',
    )
    for (const d of datasets) {
      const s = await send<{ version: number; policy: Policy }>(
        api,
        token,
        'get',
        `/api/v1/permissions/datasets/${d.key}`,
      )
      const p = s.policy
      if (!p.rowsEnabled && p.rules.length === 0 && p.columns.length === 0) continue
      await send(api, token, 'put', `/api/v1/permissions/datasets/${d.key}?version=${s.version}`, {
        rowsEnabled: false,
        unmatched: 'NONE',
        rules: [],
        columns: [],
      })
    }
  } finally {
    await api.dispose()
  }
})

const nav = (w: BiWorld): Locator => orgNav(w)

const openOrg = async (w: BiWorld): Promise<void> => {
  await w.page
    .getByRole('navigation', { name: '主导航' })
    .getByRole('button', { name: '企业', exact: true })
    .click()
}

Then('I should not see the tab {string}', async function (this: BiWorld, tab: string) {
  await openOrg(this)
  // The capabilities load after sign-in; wait for a tab that is always there first.
  await expect(nav(this).getByRole('button', { name: '口径治理' })).toBeVisible()
  await expect(nav(this).getByRole('button', { name: tab })).toHaveCount(0)
})

Then('I should see the tab {string}', async function (this: BiWorld, tab: string) {
  await openOrg(this)
  await expect(nav(this).getByRole('button', { name: tab })).toBeVisible()
})

When('I open the permission tab {string}', async function (this: BiWorld, tab: string) {
  await this.page.getByRole('tab', { name: tab }).click()
  await expect(this.page.getByRole('tab', { name: tab })).toHaveAttribute('aria-selected', 'true')
})

// ------------------------------------------------------------------ groups

When(
  'I create the user group {string} with the member {string} and the attribute {string} = {string}',
  async function (this: BiWorld, name: string, member: string, attr: string, value: string) {
    await this.page.getByRole('button', { name: '新建用户组' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建用户组' })
    await dialog.getByLabel('名称', { exact: true }).fill(name)
    await dialog.getByLabel('成员：添加用户', { exact: true }).selectOption(member)
    await expect(dialog.getByRole('listitem').filter({ hasText: `（${member}）` })).toBeVisible()
    await dialog.getByLabel('属性 1 名称').fill(attr)
    await dialog.getByLabel('属性 1 取值').fill(value)
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog).toBeHidden()
  },
)

Then(
  'the user {string} should have {string} from {string}',
  async function (this: BiWorld, user: string, attr: string, source: string) {
    const row = this.page
      .getByRole('table', { name: '用户', exact: true })
      .getByRole('row')
      .filter({ hasText: user })
    await expect(row.getByText(`${attr}（来自${source}）`)).toBeAttached()
  },
)

When('I limit exporting to {string}', async function (this: BiWorld, user: string) {
  const panel = this.page.getByRole('region', { name: '导出权限' })
  await panel.getByLabel('仅指定的人和平台管理员').check()
  await panel.getByLabel('可以导出：添加用户', { exact: true }).selectOption(user)
  await panel.getByRole('button', { name: '保存导出权限' }).click()
})

Then(
  'exporting the dashboard should be refused with {string}',
  async function (this: BiWorld, text: string) {
    const menu = await openBoardMenu(this, '分享')
    await menu.getByRole('menuitem', { name: '导出 Excel' }).click()
    await expect(this.page.getByRole('alert').filter({ hasText: text })).toBeVisible()
  },
)

When(
  'I create the user group {string} for the company group {string} with the attribute {string} = {string}',
  async function (this: BiWorld, name: string, company: string, attr: string, value: string) {
    await this.page.getByRole('button', { name: '新建用户组' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建用户组' })
    await dialog.getByLabel('名称', { exact: true }).fill(name)
    await dialog.getByLabel('对应的企业用户组').fill(company)
    await dialog.getByLabel('属性 1 名称').fill(attr)
    await dialog.getByLabel('属性 1 取值').fill(value)
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog).toBeHidden()
  },
)

Then(
  'the user {string} should be synced into {string}',
  async function (this: BiWorld, user: string, group: string) {
    const row = this.page
      .getByRole('table', { name: '用户', exact: true })
      .getByRole('row')
      .filter({ hasText: user })
    await expect(row.getByText(`企业同步：${group}`)).toBeVisible()
  },
)

// ------------------------------------------------------------------ dataset rules

When('I open the dataset permissions of {string}', async function (this: BiWorld, dataset: string) {
  await this.page
    .getByRole('table', { name: '数据集权限' })
    .getByRole('button', { name: dataset })
    .click()
  await expect(this.page.getByRole('heading', { name: dataset, level: 2 })).toBeVisible()
})

When('I turn on the dataset row permissions', async function (this: BiWorld) {
  await this.page.getByLabel('开启数据集行权限').check()
})

Then(
  'the permission editor should keep changes until I confirm discarding them',
  async function (this: BiWorld) {
    const page = this.page
    const enabled = page.getByLabel('开启数据集行权限')
    const dialog = page.getByRole('dialog', { name: '放弃修改' })
    for (const name of ['← 数据集权限', '权限预览', '放弃修改']) {
      const trigger = page.getByRole('button', { name, exact: true })
      await trigger.click()
      await expect(dialog).toContainText('交易渠道日汇总')
      await dialog.getByRole('button', { name: '取消' }).click()
      await expect(trigger).toBeFocused()
      await expect(enabled).toBeChecked()
    }
    await page.getByRole('button', { name: '放弃修改' }).click()
    await dialog.getByRole('button', { name: '确认放弃' }).click()
    await expect(enabled).not.toBeChecked()
    await expect(page.getByRole('button', { name: '放弃修改' })).toBeDisabled()
  },
)

When('I show everyone all rows unless a rule applies', async function (this: BiWorld) {
  await this.page.getByLabel('看到全部数据，仍受限制规则约束').check()
})

When(
  'I add the restricting rule {string} for {string} where {string} is not {string}',
  async function (this: BiWorld, name: string, user: string, field: string, value: string) {
    await this.page.getByRole('button', { name: '新建规则' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建规则' })
    await dialog.getByLabel('规则名称').fill(name)
    await dialog.getByLabel(/^限制：/).check()
    await dialog.getByLabel('适用对象：添加用户', { exact: true }).selectOption(user)
    await dialog.getByLabel('条件 1 字段').selectOption({ label: field })
    await dialog.getByLabel('条件 1 方式').selectOption({ label: '不属于' })
    await dialog.getByLabel('条件 1 取值').fill(value)
    await dialog.getByRole('button', { name: '确定' }).click()
    await expect(dialog).toBeHidden()
    const row = this.page
      .getByRole('table', { name: '行权限规则' })
      .getByRole('row')
      .filter({ hasText: name })
    await expect(row).toContainText('限制')
    await expect(row).toContainText(`${field} 不属于 ${value}`)
  },
)

When(
  'I add the row rule {string} for {string} where {string} is {string}',
  async function (this: BiWorld, name: string, user: string, field: string, value: string) {
    await this.page.getByRole('button', { name: '新建规则' }).click()
    const dialog = this.page.getByRole('dialog', { name: '新建规则' })
    await dialog.getByLabel('规则名称').fill(name)
    await dialog.getByLabel('适用对象：添加用户', { exact: true }).selectOption(user)
    await dialog.getByLabel('条件 1 字段').selectOption({ label: field })
    await dialog.getByLabel('条件 1 取值').fill(value)
    await dialog.getByRole('button', { name: '确定' }).click()
    await expect(dialog).toBeHidden()
    await expect(
      this.page
        .getByRole('table', { name: '行权限规则' })
        .getByRole('row')
        .filter({ hasText: name }),
    ).toContainText(`${field} 属于 ${value}`)
  },
)

When('I mask the field {string} keeping its ends', async function (this: BiWorld, field: string) {
  const select = this.page.getByLabel(`${field} 超出密级时`)
  await select.selectOption('KEEP_ENDS')
})

When('I save the dataset permissions', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '保存', exact: true }).click()
})

// ------------------------------------------------------------------ preview

When(
  'I preview the permissions of {string} in {string}',
  async function (this: BiWorld, user: string, dataset: string) {
    await this.page.getByRole('button', { name: '权限预览' }).click()
    await this.page.getByLabel('用户').selectOption(user)
    await this.page.getByLabel('数据集').selectOption({ label: dataset })
    await expect(this.page.getByRole('list', { name: '行权限说明' })).toBeVisible({
      timeout: DATA_TIMEOUT,
    })
  },
)

Then('the explanation should say {string}', async function (this: BiWorld, text: string) {
  await expect(
    this.page
      .getByRole('list', { name: '行权限说明' })
      .getByRole('listitem')
      .filter({ hasText: text }),
  ).toHaveCount(1)
})

Then(
  'the field {string} should be {string}',
  async function (this: BiWorld, field: string, access: string) {
    const row = this.page
      .getByRole('table', { name: '字段可见性' })
      .getByRole('row')
      .filter({ hasText: field })
    await expect(row).toContainText(access)
  },
)

When('I preview the rows as that user', async function (this: BiWorld) {
  await this.page.getByRole('button', { name: '预览明细' }).click()
  await expect(this.page.getByRole('table', { name: '明细预览' })).toBeVisible({
    timeout: DATA_TIMEOUT,
  })
})

async function column(w: BiWorld, name: string): Promise<string[]> {
  const table = w.page.getByRole('table', { name: '明细预览' })
  const headers = await table.getByRole('columnheader').allTextContents()
  const i = headers.indexOf(name)
  expect(i, `column ${name} in ${headers.join(', ')}`).toBeGreaterThanOrEqual(0)
  const cells = await table.locator(`tbody tr td:nth-child(${i + 1})`).allTextContents()
  expect(cells.length).toBeGreaterThan(0)
  return cells
}

Then(
  'every row should have {string} in the column {string}',
  async function (this: BiWorld, value: string, name: string) {
    expect(new Set(await column(this, name))).toEqual(new Set([value]))
  },
)

Then(
  'every value in the column {string} should be masked',
  async function (this: BiWorld, name: string) {
    for (const v of await column(this, name)) expect(v).toMatch(/^.{3}\*+.{4}$|^\*{6}$/)
  },
)

Then('the answer should contain the rows in any order:', async function (this: BiWorld, table) {
  const expected = (table.raw() as string[][]).map((r) => r[0] ?? '').sort()
  const rows = this.page
    .getByRole('region', { name: '回答' })
    .last()
    .getByRole('table')
    .locator('tbody tr')
  await expect(rows).toHaveCount(expected.length)
  const firsts = await rows.locator('td:first-child').allTextContents()
  expect(firsts.sort()).toEqual(expected)
})

When('I open the permission dialog {string}', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name, exact: true }).click()
  await expect(this.page.getByRole('dialog', { name })).toBeVisible()
})

When('I close the dialog', async function (this: BiWorld) {
  const dialog = this.page.getByRole('dialog')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
})
