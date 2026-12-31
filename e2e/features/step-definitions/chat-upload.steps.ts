import { After, Then, When } from '@cucumber/cucumber'
import { expect, type Locator, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { signedIn } from './dashboard.steps.ts'

const question = (page: Page) => page.getByRole('textbox', { name: '问题', exact: true })
const path = '/api/v1/question-files'
const confirm = (page: Page) => page.getByRole('dialog', { name: '确认文件设置' })
const adjust = (page: Page) => page.getByRole('button', { name: '调整文件字段' })
const traffic = (panel: Locator) => panel.getByLabel('流量的汇总方式', { exact: true })
const shot = (page: Page, name: string) =>
  page.screenshot({ path: 'cucumber-report/chat-upload-' + name + '.png', animations: 'disabled' })

async function choose(page: Page, file: string, text?: string) {
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser'),
    page.getByRole('button', { name: '上传文件', exact: true }).click(),
  ])
  await chooser.setFiles(
    text === undefined
      ? 'features/fixtures/' + file
      : {
          name: file,
          mimeType: file.endsWith('.tsv') ? 'text/tab-separated-values' : 'text/csv',
          buffer: Buffer.from(text),
        },
  )
}

// 调整汇总后原文件仍可被历史会话引用，逐份记录并清理。
async function save(world: BiWorld, action: () => Promise<void>, endpoint = path) {
  const [response] = await Promise.all([
    world.page.waitForResponse(
      (r) => new URL(r.url()).pathname === endpoint && r.request().method() === 'POST',
    ),
    action(),
  ])
  expect(response.ok()).toBe(true)
  const view = (await response.json()) as { key: string; metrics: string[] }
  world.notes.set('file:' + view.key, view.key)
  world.notes.set('currentFile', view.key)
  return view
}

async function checkLayout(panel: Locator) {
  await expect(panel).toBeVisible()
  const fits = await panel.evaluate((root) => {
    // 正文独立滚动，避免把已被裁掉的部分误判成与固定页脚重叠。
    return (
      root.scrollWidth <= root.clientWidth + 1 &&
      [...root.children].every((section) => {
        // 输入框的读屏标签按设计裁成 1px，仍需检查所有可见区域的水平溢出。
        if (section.matches('label.visually-hidden')) return true
        const controls = [...section.querySelectorAll('input, select, button')]
          .map((el) => el.getBoundingClientRect())
          .filter((rect) => rect.width > 0 && rect.height > 0)
        return (
          section.scrollWidth <= section.clientWidth + 1 &&
          controls.every((a, i) =>
            controls
              .slice(i + 1)
              .every(
                (b) =>
                  a.left >= b.right || b.left >= a.right || a.top >= b.bottom || b.top >= a.bottom,
              ),
          )
        )
      })
    )
  })
  expect(fits).toBe(true)
}

When('I attach a sales file and build a question from its fields', async function (this: BiWorld) {
  const page = this.page
  const file = await save(this, () =>
    choose(
      page,
      '销售明细.csv',
      '订单日期,地区,渠道,销售额,销量\n2018-01-02,华东,自营,35,5\n2018-04-03,华南,自营,60,15\n2018-12-08,华东,门店,65,6',
    ),
  )
  expect(file.metrics).toEqual(['销售额', '销量', '记录数'])
  await expect(adjust(page)).toBeEnabled()
  const box = question(page)
  const by = page.getByLabel('文件问数分组')
  const metric = page.getByLabel('文件问数指标')
  await expect(box).toHaveValue('')
  await by.selectOption('地区')
  await expect(box).toHaveValue('销售额，按地区拆开')
  await metric.selectOption('销量')
  await expect(box).toHaveValue('销量，按地区拆开')
  await box.fill('只看去年门店的销售额')
  await by.selectOption('渠道')
  await expect(box).toHaveValue('只看去年门店的销售额')
  await page.getByRole('button', { name: '替换草稿' }).click()
  await expect(box).toHaveValue('销售额，按渠道拆开')
  await adjust(page).click()
  const panel = page.getByRole('region', { name: '文件字段' })
  await panel.getByRole('button', { name: '地区', exact: true }).click()
  await shot(page, 'sales-panel')
  await panel.getByRole('button', { name: '应用并收起' }).click()
  await expect(box).toHaveValue('销售额，按地区拆开')
  await expect(page.locator('.bubble.user')).toHaveCount(0)
  await shot(page, 'sales-ready')
  const before = page.viewportSize()
  await page.setViewportSize({ width: 375, height: 812 })
  await checkLayout(page.locator('.composer'))
  await shot(page, 'sales-mobile')
  if (before) await page.setViewportSize(before)
})

When(
  'I attach {string} to sum traffic in the composer',
  async function (this: BiWorld, name: string) {
    const page = this.page
    const excel = name.endsWith('.xlsx')
    this.notes.set('draft', await question(page).inputValue())
    this.notes.set('sent', String(await page.locator('.bubble.user').count()))
    const file = await save(this, () =>
      choose(page, name, excel ? undefined : '设备\t流量\n甲\t20\n乙\t34\n甲\t15'),
    )
    expect(file.metrics).toContain('流量')
    await expect(confirm(page)).toBeHidden()
    await expect(adjust(page)).toBeEnabled()
    await expect(page.locator('.composer')).not.toContainText(/手机号|TEST-A/)
    await shot(page, excel ? 'inline-light' : 'inline-dark')
  },
)

Then(
  'only {string} should be selected with my unsent draft',
  async function (this: BiWorld, name: string) {
    const page = this.page
    const selected = page.getByRole('list', { name: '限定的数据' }).getByRole('listitem')
    await expect(selected).toHaveCount(1)
    await expect(selected).toContainText(name)
    await expect(question(page)).toHaveValue(this.notes.get('draft') ?? '')
    await expect(page.locator('.bubble.user')).toHaveCount(Number(this.notes.get('sent')))
  },
)

async function openFields(page: Page, mobile = false) {
  await adjust(page).click()
  const panel = page.getByRole(mobile ? 'dialog' : 'region', { name: '文件字段', exact: true })
  await expect(traffic(panel)).toHaveValue('SUM')
  await checkLayout(panel)
  return panel
}

When('I cancel editing the attached Excel fields', async function (this: BiWorld) {
  const panel = await openFields(this.page)
  await expect(panel.getByLabel('日期字段')).toHaveValue('field_1')
  await expect(panel).not.toContainText(/手机号|TEST-A/)
  await shot(this.page, 'panel-light')
  await traffic(panel).selectOption('AVG')
  await panel.getByRole('button', { name: '取消', exact: true }).click()
  await expect(panel).toBeHidden()
})

When(
  'I switch from the report to the file fields and apply average traffic',
  async function (this: BiWorld) {
    const page = this.page
    const report = page.getByRole('complementary', { name: '研报预览' })
    await expect(report).toBeVisible()
    const panel = await openFields(page)
    await expect(report).toBeHidden()
    await traffic(panel).selectOption('AVG')
    await shot(page, 'panel-report')
    const original = this.notes.get('currentFile')
    const revised = await save(
      this,
      () => panel.getByRole('button', { name: '应用并收起' }).click(),
      path + '/' + original + '/adjust',
    )
    expect(revised.key).not.toBe(original)
    expect(revised.metrics).toContain('平均流量')
    await expect(panel).toBeHidden()
    await expect(report).toBeVisible()
    await expect(page.locator('.bubble.user')).toHaveCount(2)
  },
)

When('I reselect {string} from recent uploads', async function (this: BiWorld, name: string) {
  await this.page.getByRole('button', { name: '取消限定「' + name + '」' }).click()
  await this.page.getByRole('button', { name: '最近上传', exact: true }).click()
  await this.page.getByRole('button', { name: '使用文件「' + name + '」' }).click()
  await expect(adjust(this.page)).toBeEnabled()
})

When('I inspect the undated file in the mobile field drawer', async function (this: BiWorld) {
  const page = this.page
  const before = page.viewportSize()
  await page.setViewportSize({ width: 390, height: 844 })
  const panel = await openFields(page, true)
  await expect(panel.getByLabel('日期字段')).toHaveCount(0)
  await expect(panel.getByRole('button', { name: '应用并收起' })).toBeInViewport()
  await shot(page, 'drawer-dark')
  await page.keyboard.press('Escape')
  await expect(panel).toBeHidden()
  await expect(question(page)).toBeInViewport()
  if (before) await page.setViewportSize(before)
})

async function inspectSheet(page: Page, action: () => Promise<unknown>, expected: string) {
  // 分开核对工作簿识别和对话框渲染，先监听请求，避免快速响应丢失。
  const [response] = await Promise.all([
    page.waitForResponse(
      (r) => new URL(r.url()).pathname === path + '/inspect' && r.request().method() === 'POST',
    ),
    action(),
  ])
  expect(response.ok()).toBe(true)
  const info = (await response.json()) as { sheet: string; sheets: { name: string }[] }
  expect(info.sheet).toBe(expected)
  expect(info.sheets.map((sheet) => sheet.name)).toEqual(['说明', '明细'])
}

async function selectSheet(page: Page) {
  await inspectSheet(page, () => choose(page, 'device-traffic.xlsx'), '')
  const dialog = confirm(page)
  const sheet = dialog.getByLabel('工作表', { exact: true })
  await expect(sheet).toHaveValue('')
  await expect(dialog.getByRole('button', { name: '使用此文件' })).toBeDisabled()
  await inspectSheet(page, () => sheet.selectOption('明细'), '明细')
  await expect(dialog.getByLabel('入流量的汇总方式')).toBeVisible()
  return dialog
}

When('I cancel attaching a different worksheet', async function (this: BiWorld) {
  const dialog = await selectSheet(this.page)
  await this.page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
})

When('I try attaching a CSV without data rows', async function (this: BiWorld) {
  await choose(this.page, 'empty.csv', '设备,流量\n')
  await expect(this.page.locator('.composer').getByRole('alert')).toContainText('至少一行数据')
  await expect(confirm(this.page)).toBeHidden()
})

async function useFile(world: BiWorld, dialog: Locator) {
  await checkLayout(dialog)
  const result = await save(world, () => dialog.getByRole('button', { name: '使用此文件' }).click())
  await expect(dialog).toBeHidden()
  await expect(adjust(world.page)).toBeEnabled()
  return result
}

When('I confirm the traffic detail sheet of a workbook', async function (this: BiWorld) {
  const dialog = await selectSheet(this.page)
  await dialog.getByLabel('入流量的汇总方式').selectOption('SUM')
  await shot(this.page, 'workbook-light')
  const view = await useFile(this, dialog)
  expect(view.metrics).toContain('入流量')
})

When(
  'I confirm delivery date and average price for an ambiguous file',
  async function (this: BiWorld) {
    await choose(
      this.page,
      '交货.csv',
      '下单日期,交货日期,设备,单价\n2026-11-01,2026-12-08,甲,10\n2026-11-03,2026-12-10,甲,20\n2026-11-06,2026-12-11,乙,30\n2026-12-09,2026-12-14,乙,120',
    )
    const dialog = confirm(this.page)
    const date = dialog.getByLabel('日期字段')
    const price = dialog.getByLabel('单价的汇总方式')
    await expect(date).toHaveValue('')
    await expect(price).toHaveValue('')
    await price.selectOption('AVG')
    await expect(dialog.getByRole('button', { name: '使用此文件' })).toBeDisabled()
    await date.selectOption('field_2')
    await shot(this.page, 'ambiguous-dark')
    const view = await useFile(this, dialog)
    expect(view.metrics).toContain('平均单价')
  },
)

Then(
  'the latest file answer should show the date scope {string}',
  async function (this: BiWorld, scope: string) {
    await expect(this.page.locator('.turn').last().locator('.source-line')).toContainText(scope)
  },
)

Then('the file report should show caliber {string}', async function (this: BiWorld, label: string) {
  const page = this.page
  const turn = page.locator('.turn').last()
  const report = page.getByRole('complementary', { name: '研报预览' })
  const hidden = /chatfile_[a-f0-9]{32}/
  await expect(turn.locator('.lineage')).toContainText('口径：' + label)
  await expect(turn.locator('th[title*="chatfile_"]')).toHaveCount(0)
  await expect(report).toContainText('口径：' + label)
  await expect(report).toContainText('文件统计')
  await expect(report).not.toContainText(hidden)
  if (label === '平均流量') {
    await expect(report).toContainText('不限日期')
    await shot(page, 'report-average')
  }
  await report.getByRole('tab', { name: '明细数据' }).click()
  await expect(report.locator('.lineage')).toContainText('口径：' + label)
  await expect(report.locator('th[title*="chatfile_"]')).toHaveCount(0)
  await report.getByRole('tab', { name: '口径溯源' }).click()
  await expect(report.getByRole('region', { name: '指标口径定义' })).toContainText(
    label.replace('（求和）', ''),
  )
  await expect(report).not.toContainText(hidden)
  await report.getByRole('tab', { name: '分析概览' }).click()
})

Then(
  'the first file report should still use {string}',
  async function (this: BiWorld, label: string) {
    await this.page.locator('.turn').first().getByRole('button', { name: '右侧研报' }).click()
    const report = this.page.getByRole('complementary', { name: '研报预览' })
    await expect(report).toContainText('口径：' + label)
    await expect(report).toContainText('本期 2026-12-07 至 2026-12-13')
    await expect(report).not.toContainText('平均流量')
  },
)

After({ tags: '@chat-upload' }, async function (this: BiWorld) {
  const keys = [...this.notes].filter(([name]) => name.startsWith('file:')).map(([, key]) => key)
  if (!keys.length || !this.current) return
  const { api, token } = await signedIn(this.current.user)
  try {
    const results = await Promise.all(
      keys.map((key) =>
        api.delete(path + '/' + encodeURIComponent(key), {
          headers: { Authorization: 'Bearer ' + token },
        }),
      ),
    )
    for (const result of results) expect(result.ok()).toBe(true)
  } finally {
    await api.dispose()
  }
})
