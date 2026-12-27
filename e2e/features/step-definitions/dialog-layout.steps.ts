import { Then, When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

When('I use the dialog appearance {string}', async function (this: BiWorld, theme: string) {
  await useTheme(this.page, theme)
  this.notes.set('dialog-theme', theme)
})

Then(
  'the dialog {string} keeps {string} visible while scrolling',
  async function (this: BiWorld, title: string, action: string) {
    const page = this.page
    const dialog = page.getByRole('dialog', { name: title })
    const body = dialog.locator('.bi-dialog-body')
    const close = dialog.getByRole('button', { name: '关闭弹窗' })
    const submit = dialog.getByRole('button', { name: action, exact: true })
    await expect(dialog.getByLabel('添加收件人')).toContainText(
      '华东大区销售中心经营报表审核负责人',
    )
    for (const width of [1440, 360]) {
      await page.setViewportSize({ width, height: 720 })
      await body.evaluate((el) => {
        el.scrollTop = 0
      })
      await dialog.screenshot({
        path: `cucumber-report/${this.notes.get('dialog-theme')}-${title}-${width}.png`,
      })
      await expect(close).toBeInViewport({ ratio: 1 })
      await expect(submit).toBeInViewport({ ratio: 1 })
      const header = await close.boundingBox()
      const footer = await submit.boundingBox()
      const overflow = await body.evaluate((el) => {
        el.scrollTop = el.scrollHeight
        return { horizontal: el.scrollWidth - el.clientWidth, scrolled: el.scrollTop }
      })
      expect(overflow.horizontal).toBeLessThanOrEqual(1)
      expect(overflow.scrolled).toBeGreaterThan(0)
      expect(await close.boundingBox()).toEqual(header)
      expect(await submit.boundingBox()).toEqual(footer)
    }
  },
)

Then(
  'cancelling the alert editor preserves {string}',
  async function (this: BiWorld, name: string) {
    const dialog = this.page.getByRole('dialog', { name: '编辑告警' })
    await dialog.getByLabel('名称').fill('')
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    const alert = dialog.getByRole('alert')
    await expect(alert).toContainText('请填写名称')
    await expect(alert).toBeInViewport({ ratio: 1 })
    await dialog.getByLabel('名称').fill('未保存的修改')
    await expect(alert).toBeHidden()
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
    await expect(this.page.getByRole('table', { name: '告警' })).toContainText(name)
  },
)

Then(
  'I can create a dashboard named {string} using Enter',
  async function (this: BiWorld, name: string) {
    const trigger = this.page.getByRole('button', { name: '新建看板' }).first()
    await trigger.click()
    const dialog = this.page.getByRole('dialog', { name: '新建看板' })
    await dialog.getByRole('button', { name: '关闭弹窗' }).click()
    await expect(trigger).toBeFocused()
    await trigger.click()
    const title = dialog.getByLabel('名称', { exact: true })
    await title.fill(name)
    await dialog.screenshot({ path: 'cucumber-report/create-dashboard.png' })
    await title.press('Enter')
    await expect(dialog).toBeHidden()
    await expect(this.page.getByRole('heading', { name, level: 2 })).toBeVisible()
  },
)
