import { readFile } from 'node:fs/promises'
import { Given, Then, When, After } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

const files = [
  {
    key: 'ask_csv',
    dataset: '验收设备浏览',
    metric: '设备浏览量',
    csv: '日期,设备,流量,工单号\n2026-12-08,甲,35,002\n2026-12-10,乙,15,003',
  },
  { key: 'ask_excel', dataset: '验收设备采集', metric: '设备采集量', csv: '' },
  {
    key: 'ask_city',
    dataset: '验收城市客流',
    metric: '城市客流量',
    csv: '日期,城市,客流,商圈\n2026-12-08,杭州,37,北区\n2026-12-10,上海,51,东区',
  },
]

Given(
  'three files with overlapping dimension names have been modeled',
  async function (this: BiWorld) {
    const { api, token } = await signedIn('sam')
    try {
      for (const f of files) {
        const file = f.csv
          ? { name: 'data.csv', mimeType: 'text/csv', buffer: Buffer.from(f.csv) }
          : {
              name: 'measurements.xlsx',
              mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
              buffer: await readFile(new URL('../fixtures/measurements.xlsx', import.meta.url)),
            }
        const response = await api.post('/api/v1/datasources/upload', {
          headers: { Authorization: 'Bearer ' + token },
          multipart: { name: f.dataset, key: f.key, file },
        })
        expect(response.status()).toBe(201)
        this.notes.set(f.key, 'uploaded')
        const key = f.key + '_model'
        const view = await send<{ draft: Record<string, unknown>; version: number }>(
          api,
          token,
          'post',
          '/api/v1/datasets',
          { key, name: f.dataset, domain: 'trade', dataSource: f.key, table: 'uploaded_data' },
        )
        this.notes.set(f.key, 'modeled')
        const metrics = [
          {
            key: f.key + '_value',
            name: f.metric,
            synonyms: [],
            description: '',
            aggregation: { function: 'SUM', field: 'field_3' },
            filters: [],
            additivity: 'ADDITIVE',
            unit: '次',
            format: 'number',
            polarity: 'HIGHER_BETTER',
          },
        ]
        const path = '/api/v1/datasets/' + key
        const updated = await send<{ version: number }>(
          api,
          token,
          'put',
          path + '?version=' + String(view.version),
          { ...view.draft, grain: '每日', metrics },
        )
        await send(api, token, 'post', path + '/publish?version=' + String(updated.version))
      }
    } finally {
      await api.dispose()
    }
  },
)
After({ tags: '@file-breakdown' }, async function (this: BiWorld) {
  const { api, token } = await signedIn('sam')
  const headers = { Authorization: 'Bearer ' + token }
  try {
    for (const { key } of files) {
      if (this.notes.get(key) === 'modeled')
        expect((await api.delete('/api/v1/datasets/' + key + '_model', { headers })).ok()).toBe(
          true,
        )
      if (this.notes.has(key))
        expect((await api.delete('/api/v1/datasources/' + key, { headers })).ok()).toBe(true)
    }
  } finally {
    await api.dispose()
  }
})

Then(
  'the newest breakdown should show {string} with {string} {int} and {string} {int}',
  async function (
    this: BiWorld,
    dimension: string,
    first: string,
    a: number,
    second: string,
    b: number,
  ) {
    const table = this.page.locator('.turn').last().getByRole('table', { name: '查询结果' })
    await expect(table.getByRole('columnheader', { name: dimension, exact: true })).toBeVisible({
      timeout: 20000,
    })
    await expect(table.locator('tbody tr')).toHaveCount(2)
    for (const [label, value] of [
      [first, a],
      [second, b],
    ] as const) {
      const row = table
        .getByRole('row')
        .filter({ has: this.page.getByRole('cell', { name: label, exact: true }) })
      await expect(row.locator('td').last()).toHaveText(
        new RegExp('^' + String(value) + '(?:\\.0+)?(?:次)?$'),
      )
    }
  },
)

Then('the automatic weekly report should be final and unique', async function (this: BiWorld) {
  const turn = this.page.locator('.turn').last()
  await expect(turn.getByText('执行完毕', { exact: true })).toBeVisible({ timeout: 30000 })
  await expect(turn.getByRole('region', { name: '分析报告' })).toHaveCount(1)
  await expect(turn.getByRole('region', { name: '审查结论' })).toHaveCount(1)
  await expect(turn.locator('li[data-status="DONE"]')).toHaveCount(5)
  await expect(turn.getByRole('button', { name: '确认并执行' })).toHaveCount(0)
})
When('I reopen the last automatic weekly report', async function (this: BiWorld) {
  await this.page.reload()
  await this.page
    .getByRole('navigation', { name: '会话列表' })
    .getByRole('button', { name: '上周GMV按渠道生成经营周报', exact: true })
    .first()
    .click()
})
