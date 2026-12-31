import { After, Given, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import { signedIn, send } from './dashboard.steps.ts'
import { useTheme } from './session.steps.ts'
import type { BiWorld } from '../support/world.ts'

const root = '/api/v1/ontology'
const settings = root + '/explore/pilots'
type Modes = {
  revision: number
  language: string
  multiFact: boolean
  temporal: boolean
  businessChatMode: string
}

async function prepare(world: BiWorld, update = false) {
  const admin = await signedIn('ada')
  try {
    const original = await send<Modes>(admin.api, admin.token, 'get', settings)
    world.notes.set('pilot-original', JSON.stringify(original))
    if (update)
      await send(admin.api, admin.token, 'put', settings, {
        ...original,
        language: 'ACTIVE',
        multiFact: true,
        temporal: true,
      })
  } finally {
    await admin.api.dispose()
  }
}

When('I enable the governed question pilots', async function (this: BiWorld) {
  await prepare(this)
  const page = this.page
  await page.getByRole('button', { name: '业务对象', exact: true }).click()
  await page.getByText('发布包与效果跟踪', { exact: true }).click()
  await page.getByText('问数试点设置', { exact: true }).click()
  await page.getByLabel('多语言召回', { exact: true }).selectOption('ACTIVE')
  await page.getByRole('checkbox', { name: '跨数据集多事实分析' }).check()
  await page.getByRole('checkbox', { name: '历史归属扩展' }).check()
  await page.getByRole('button', { name: '保存试点设置' }).click()
  await expect(page.getByText(/本租户设置已生效/)).toBeVisible()
  await page.screenshot({
    path: 'cucumber-report/pilots-light.png',
    fullPage: true,
    animations: 'disabled',
  })
})

Given('I have a published object for the question pilot', async function (this: BiWorld) {
  await prepare(this, true)
  const steward = await signedIn('sam')
  const admin = await signedIn('ada')
  try {
    const draft = await send<{ id: string }>(steward.api, steward.token, 'post', root + '/drafts', {
      definition: {
        id: '',
        revision: 0,
        kind: 'OBJECT',
        key: 'pilot_receipts',
        label: '收款分布核对',
        domain: 'trade',
        stewardRef: 'sam',
        dataset: 'ds_trade',
        grain: '渠道与省份每日',
        identityFields: ['province', 'channel', 'dt'],
        metricRefs: ['gmv'],
      },
    })
    let rev = 0
    for (const step of ['validate', 'submit', 'review', 'publish']) {
      const actor = rev < 2 ? steward : admin
      await send(actor.api, actor.token, 'post', root + '/bundles/' + draft.id + '/' + step, {
        expectedRev: ++rev,
        approved: true,
      })
    }
  } finally {
    await steward.api.dispose()
    await admin.api.dispose()
  }
})

When(
  'I preview and confirm an object question in a narrow workspace',
  async function (this: BiWorld) {
    const page = this.page
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    await useTheme(page, 'dark')
    await page.setViewportSize({ width: 390, height: 840 })
    await page.getByRole('button', { name: '对象问数', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '对象问数' })
    await dialog.getByRole('radio', { name: '按问句预览' }).check()
    await dialog.getByLabel('对象问题').fill('上周按渠道看收款分布核对的GMV')
    await dialog.getByRole('button', { name: '核对条件' }).click()
    await expect(dialog).toContainText('2026-12-07 至 2026-12-13')
    await expect(dialog).toContainText('收款分布核对')
    await expect(page.getByRole('table', { name: '查询结果' })).toHaveCount(0)
    expect(await dialog.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    await page.screenshot({
      path: 'cucumber-report/pilots-dark.png',
      fullPage: true,
      animations: 'disabled',
    })
    await dialog.getByRole('button', { name: '确认取数' }).click()
    await expect(dialog).toHaveCount(0)
    await page.setViewportSize({ width: 1440, height: 960 })
    expect(errors).toEqual([])
  },
)

After({ tags: '@query-pilots' }, async function (this: BiWorld) {
  const original = this.notes.get('pilot-original')
  if (!original) return
  const previous = JSON.parse(original) as Modes
  const actor = await signedIn('ada')
  try {
    const current = await send<Modes>(actor.api, actor.token, 'get', settings)
    if (current.revision === previous.revision + 1) {
      await send(actor.api, actor.token, 'put', settings, {
        ...previous,
        revision: current.revision,
      })
      const restored = await send<Modes>(actor.api, actor.token, 'get', settings)
      expect(restored).toEqual({ ...previous, revision: current.revision + 1 })
    }
  } finally {
    await actor.api.dispose()
  }
})
