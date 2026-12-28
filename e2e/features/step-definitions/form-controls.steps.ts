import { Then } from '@cucumber/cucumber'
import { expect, type Locator } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

async function checkFields(fields: Locator[]) {
  for (const field of fields) {
    await expect(field).toHaveCSS('height', '38px')
    await expect(field).toHaveCSS('border-radius', '8px')
  }
}

Then(
  'the account form shows validation and keyboard selection in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await page.getByRole('button', { name: '新增账号' }).click()
    const dialog = page.getByRole('dialog', { name: '新增账号' })
    const login = dialog.getByLabel('登录账号', { exact: true })
    const name = dialog.getByLabel('姓名', { exact: true })
    const level = dialog.getByLabel('密级', { exact: true })
    await checkFields([login, name, level])
    await expect(level).toHaveCSS('background-image', /svg/)
    await login.fill('sales.viewer')
    await dialog.getByRole('button', { name: '创建账号' }).click()
    await expect(name).toHaveAttribute('aria-invalid', 'true')
    await expect(name).toHaveAccessibleDescription('请填写姓名')
    const viewer = dialog.getByRole('checkbox', { name: '查看者', exact: true })
    await expect(viewer).toBeChecked()
    await viewer.press('Space')
    await expect(viewer).not.toBeChecked()
    const analyst = dialog.getByRole('checkbox', { name: '分析师', exact: true })
    await analyst.press('Space')
    await expect(analyst).toBeChecked()
    await expect(analyst).toBeFocused()
    await expect(analyst).toHaveCSS('outline-style', 'solid')
    await dialog.screenshot({ path: `cucumber-report/controls-account-${theme}.png` })
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await page.getByRole('button', { name: '编辑 sam', exact: true }).click()
    const editor = page.getByRole('dialog', { name: '编辑账号' })
    const username = editor.getByLabel('登录账号', { exact: true })
    await expect(username).toBeDisabled()
    await expect(username).toHaveCSS('cursor', 'not-allowed')
    await editor.getByRole('button', { name: '取消' }).click()
  },
)

Then(
  'the alert form supports keyboard navigation and narrow screens in {string}',
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const dialog = page.getByRole('dialog', { name: '新建告警' })
    const weekly = dialog.getByRole('radio', { name: '每周一检查上周' })
    const daily = dialog.getByRole('radio', { name: '每天检查昨天' })
    await checkFields([
      dialog.getByLabel('名称', { exact: true }),
      dialog.getByLabel('指标', { exact: true }),
      dialog.getByLabel('检查时刻'),
    ])
    await expect(weekly).toBeChecked()
    await weekly.press('ArrowRight')
    await expect(daily).toBeChecked()
    await expect(weekly).not.toBeChecked()
    await expect(daily).toBeFocused()
    await expect(daily).toHaveCSS('width', '16px')
    await expect(daily).toHaveCSS('border-radius', '50%')
    await daily.press('ArrowLeft')
    await expect(weekly).toBeChecked()
    await dialog.screenshot({ path: `cucumber-report/controls-alert-${theme}.png` })
    await dialog.getByLabel('添加条件', { exact: true }).selectOption({ label: '渠道' })
    const values = dialog.getByRole('listbox', { name: '渠道的取值' })
    await expect(values).toHaveCSS('background-image', 'none')
    await values.selectOption({ label: '直播' })
    await expect(values).toHaveValues(['直播'])
    await page.setViewportSize({ width: 360, height: 740 })
    const inbox = dialog.getByRole('checkbox', { name: '消息中心' })
    await expect(inbox).toBeChecked()
    await expect(inbox).toHaveCSS('width', '16px')
    await expect(inbox).toHaveCSS('height', '16px')
    await inbox.scrollIntoViewIfNeeded()
    await dialog.screenshot({ path: `cucumber-report/controls-mobile-${theme}.png` })
    expect(
      await dialog
        .locator('.bi-dialog-body')
        .evaluate((body) => body.scrollWidth - body.clientWidth),
    ).toBeLessThanOrEqual(1)
    await page.emulateMedia({ forcedColors: 'active' })
    await expect(daily).toHaveCSS('appearance', 'auto')
    await expect(inbox).toHaveCSS('appearance', 'auto')
    await expect(dialog.getByLabel('指标', { exact: true })).toHaveCSS('appearance', 'auto')
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
  },
)
