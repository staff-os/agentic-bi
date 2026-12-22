import { createServer } from 'node:http'
import { Then, When } from '@cucumber/cucumber'
import { expect, request } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { baseURL } from '../../test-env.ts'

const hints = (w: BiWorld) => w.page.getByRole('region', { name: '按取值推荐关联' })
const review = (w: BiWorld) => w.page.getByRole('region', { name: '数据变化' })
const drafts = (w: BiWorld) => w.page.getByRole('dialog', { name: '生成说明和同义词' })

When(
  'I create a dataset {string} with key {string} from the query {string}',
  async function (this: BiWorld, name: string, key: string, sql: string) {
    await this.page.getByRole('button', { name: '新建数据集' }).click()
    const form = this.page.getByRole('form', { name: '新建数据集' })
    await form.getByRole('radio', { name: '写 SQL' }).check()
    await form.getByLabel('主表 SQL').fill(sql)
    await form.getByLabel('名称', { exact: true }).fill(name)
    await form.getByLabel('标识', { exact: true }).fill(key)
    await form.getByRole('button', { name: '创建并开始建模' }).click()
    await expect(this.page.getByRole('heading', { level: 2, name: new RegExp(name) })).toBeVisible()
  },
)

When('I look for joins by value', async function (this: BiWorld) {
  await hints(this).getByRole('button', { name: '按取值查找关联' }).click()
})

Then(
  'the join {string} to {string} should be recommended with {string}',
  async function (this: BiWorld, column: string, table: string, rate: string) {
    const row = hints(this)
      .getByRole('table', { name: '推荐关联' })
      .getByRole('row', { name: new RegExp(table) })
    await expect(row).toHaveCount(1, { timeout: 20_000 })
    await expect(row).toContainText(`${column} = `)
    await expect(row).toContainText(rate)
    await expect(this.page.getByText('还没有关联表。')).toBeVisible()
  },
)

When(
  'I use the recommended join {string} to {string}',
  async function (this: BiWorld, column: string, table: string) {
    await hints(this)
      .getByRole('button', { name: new RegExp(`^使用关联 ${column} = ${table}`) })
      .click()
    const dialog = this.page.getByRole('dialog', { name: '添加关联表' })
    await expect(dialog.getByLabel('主表列 1')).toHaveValue(column)
    await expect(dialog.getByLabel('维表列 1')).not.toHaveValue('')
    await dialog.getByRole('button', { name: '确定并检查' }).click()
    await expect(dialog).toBeHidden()
  },
)

When('I collect the values of the field {string}', async function (this: BiWorld, field: string) {
  await this.page.getByRole('tab', { name: /^字段/ }).click()
  await this.page
    .getByRole('row', { name: new RegExp(`^${field} `) })
    .getByRole('button', { name: /^维度：/ })
    .click()
  const panel = this.page.getByRole('complementary', { name: '语义维度' })
  await panel.getByRole('button', { name: '采集取值' }).click()
  await expect(panel.getByRole('status')).toContainText('采集到 2 个取值', { timeout: 20_000 })
})

When('I change the query to {string}', async function (this: BiWorld, sql: string) {
  await this.page.getByRole('tab', { name: '表关系' }).click()
  const base = this.page.getByRole('region', { name: '自定义 SQL 主表' })
  await base.getByRole('textbox', { name: '自定义 SQL 主表' }).fill(sql)
  await base.getByRole('button', { name: '检查 SQL' }).click()
  await expect(base.getByRole('status')).toContainText('检查通过', { timeout: 20_000 })
  await base.getByRole('button', { name: '应用 SQL 到草稿' }).click()
})

When('I check the dataset for changes', async function (this: BiWorld) {
  await review(this).getByRole('button', { name: '立即检查' }).click()
})

Then('{int} changes should wait for review', async function (this: BiWorld, n: number) {
  const items = review(this).getByRole('list', { name: '待复核的变化' }).getByRole('listitem')
  await expect(items).toHaveCount(n, { timeout: 20_000 })
})

When('I ignore the new value {string}', async function (this: BiWorld, value: string) {
  await review(this)
    .getByRole('button', { name: new RegExp(`^忽略：.*「${value}」$`) })
    .click()
  await expect(review(this)).not.toContainText(value)
})

When('I take in the new value {string}', async function (this: BiWorld, value: string) {
  await review(this)
    .getByRole('button', { name: `加入取值：${value}` })
    .click()
})

Then('no changes should wait for review', async function (this: BiWorld) {
  await expect(review(this).getByRole('listitem')).toHaveCount(0)
  // 忽略和加入草稿的变化，重新检查后也不再出现。
  await this.page.getByRole('button', { name: '保存草稿' }).click()
  await expect(this.page.getByText('草稿已保存。')).toBeVisible()
  await review(this).getByRole('button', { name: '立即检查' }).click()
  await expect(review(this).getByRole('status')).toContainText('检查完成', { timeout: 20_000 })
})

When(
  'I draft texts with a local model that answers {string} and {string} for {string}',
  { timeout: 60_000 },
  async function (this: BiWorld, description: string, words: string, field: string) {
    const asked: string[] = []
    const server = createServer((req, res) => {
      let body = ''
      req.setEncoding('utf8')
      req.on('data', (s: string) => {
        body += s
      })
      req.on('end', () => {
        asked.push(body)
        const content = JSON.stringify({
          fields: [{ key: field, description, synonyms: words.split('、') }],
        })
        res.setHeader('Content-Type', 'application/json')
        res.end(JSON.stringify({ choices: [{ message: { content } }] }))
      })
    })
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve))
    const anonymous = await request.newContext({ baseURL })
    const issued = await anonymous.post('/api/v1/dev/token/ada')
    const { token } = (await issued.json()) as { token: string }
    const api = await request.newContext({
      baseURL,
      extraHTTPHeaders: { Authorization: `Bearer ${token}` },
    })
    interface Overview {
      revision: number
      models: { id: string; name: string }[]
      options: { routing: { query: string; analysis: string; fallback: string } }
    }
    const overview = async () => (await (await api.get('/api/v1/models')).json()) as Overview
    const before = await overview()
    try {
      const address = server.address()
      if (!address || typeof address === 'string') throw new Error('本地测试服务启动失败')
      const created = await api.post(`/api/v1/models?revision=${before.revision}`, {
        data: {
          name: '说明草稿模型',
          provider: 'Custom',
          url: `http://127.0.0.1:${address.port}/v1`,
          model: 'local',
          timeout: 10,
          enabled: true,
          apiKey: '',
          clearKey: false,
        },
      })
      expect(created.ok()).toBe(true)
      const saved = await overview()
      const id = saved.models.find((m) => m.name === '说明草稿模型')?.id
      const routed = await api.put(`/api/v1/models/routing?revision=${saved.revision}`, {
        data: { ...before.options.routing, analysis: id },
      })
      expect(routed.ok()).toBe(true)

      await this.page.getByRole('tab', { name: /^字段/ }).click()
      await this.page.getByRole('button', { name: '生成说明和同义词' }).click()
      await drafts(this).getByRole('button', { name: '生成草稿' }).click()
      await expect(drafts(this).getByRole('status')).toContainText('得到 1 份草稿', {
        timeout: 30_000,
      })
      expect(asked).toHaveLength(1)
      expect(asked[0]).toContain(field)
      expect(asked[0]).not.toContain('phone')
      expect(asked[0]).not.toContain('直播')
    } finally {
      // 恢复原来的模型分配，避免影响其他场景。
      const now = await overview()
      await api.put(`/api/v1/models/routing?revision=${now.revision}`, {
        data: before.options.routing,
      })
      const last = await overview()
      const added = last.models.find((m) => m.name === '说明草稿模型')
      if (added) await api.delete(`/api/v1/models/${added.id}?revision=${last.revision}`)
      await api.dispose()
      await anonymous.dispose()
      server.closeAllConnections()
      server.close()
    }
  },
)

Then(
  'the synonym {string} should be refused and {string} offered',
  async function (this: BiWorld, taken: string, free: string) {
    await expect(drafts(this).getByRole('checkbox', { name: taken, exact: true })).toBeDisabled()
    await expect(drafts(this)).toContainText(`「${taken}」已经用于`)
    const offered = drafts(this).getByRole('checkbox', { name: free, exact: true })
    await expect(offered).toBeEnabled()
    await expect(offered).not.toBeChecked()
  },
)

When(
  'I take the drafted texts with the synonym {string}',
  async function (this: BiWorld, word: string) {
    await drafts(this).getByRole('checkbox', { name: word, exact: true }).check()
    await drafts(this).getByRole('button', { name: '写入草稿' }).click()
    await expect(drafts(this)).toBeHidden()
  },
)

Then(
  'the field {string} should be described as {string}',
  async function (this: BiWorld, field: string, text: string) {
    await expect(this.page.getByLabel(`${field} 字段说明`)).toHaveValue(text)
  },
)

Then(
  'the dimension of {string} should have the synonym {string}',
  async function (this: BiWorld, field: string, word: string) {
    await this.page
      .getByRole('row', { name: new RegExp(`^${field} `) })
      .getByRole('button', { name: /^维度：/ })
      .click()
    await expect(this.page.getByLabel('同义词', { exact: true })).toHaveValue(word)
  },
)
