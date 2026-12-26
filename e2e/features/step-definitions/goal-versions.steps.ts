import { useTheme } from './session.steps.ts'
import { When, Then } from '@cucumber/cucumber'
import { expect, type Page } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'

const month = '2026-05'
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
async function plan(page: Page) {
  const entry = page
    .getByRole('group', { name: '计划列表' })
    .getByRole('button', { name: new RegExp(month) })
  await entry.click()
  await expect(entry).toHaveAttribute('aria-pressed', 'true')
}

When(
  'I create the regional GMV plan and grant {string} entry rights',
  async function (this: BiWorld, user: string) {
    const p = this.page
    await button(p, '新建计划').click()
    await p.getByLabel('目标月份').fill(month)
    await p.getByLabel('实际指标与组织维度').selectOption({ label: 'GMV · 大区（gmv）' })
    await button(p, '创建计划').click()
    await plan(p)
    await button(p, '计划授权').click()
    await p.getByLabel('成员标识').fill(user)
    await button(p, '加入授权列表').click()
    await expect(p.getByRole('table', { name: '授权列表' })).toContainText(user)
    await button(p, '保存授权').click()
    await expect(p.getByRole('dialog', { name: '计划授权' })).toHaveCount(0)
    await expect(button(p, '计划授权')).toBeVisible()
  },
)
When(
  'I import the regional plan with {string} yuan as version {int}',
  async function (this: BiWorld, amount: string, rev: number) {
    const p = this.page
    await plan(p)
    await button(p, rev === 1 ? '导入目标' : '导入调整').click()
    const upload = async (value: string) => {
      await p.getByLabel('月度目标 CSV').setInputFiles({
        name: 'target.csv',
        mimeType: 'text/csv',
        buffer: Buffer.from('orgCode,parentCode,amount\n华东,,' + value + '\n'),
      })
      await button(p, '校验并预览').click()
    }
    await upload('1.005')
    await expect(p.getByRole('dialog').getByRole('alert')).toContainText('金额须非负')
    await upload(amount)
    await expect(p.getByRole('table', { name: '目标导入预览' })).toContainText(
      amount === '1000000' ? '1,000,000.00' : '1,200,000.00',
    )
    await p.getByLabel('来源批次').fill('targets-v' + rev)
    await p.getByLabel('制定或调整理由').fill('目标修订 ' + rev)
    await button(p, '确认导入草稿').click()
    await expect(button(p, 'V' + rev + ' · 草稿')).toBeVisible()
    await button(p, '提交审核').click()
    await button(p, '确认操作').click()
    await expect(button(p, 'V' + rev + ' · 待审核')).toBeVisible()
  },
)
Then('my draft requires an independent goal reviewer', async function (this: BiWorld) {
  await expect(this.page.getByText('请由另一位复核人员审核。')).toBeVisible()
  await expect(button(this.page, '审核通过')).toHaveCount(0)
})
When('I approve and publish goal version {int}', async function (this: BiWorld, rev: number) {
  const p = this.page
  await plan(p)
  await expect(button(p, 'V' + rev + ' · 待审核')).toBeVisible()
  await button(p, '审核通过').click()
  await button(p, '确认操作').click()
  await expect(button(p, 'V' + rev + ' · 待发布')).toBeVisible()
  await button(p, '确认发布').click()
  await button(p, '确认操作').click()
  await expect(button(p, 'V' + rev + ' · 已发布')).toBeVisible()
})
Then(
  'I can compare both regional plan versions and inspect their approvals',
  async function (this: BiWorld) {
    const p = this.page
    const table = p.getByRole('table', { name: '版本金额对照' })
    await expect(table).toContainText('1,200,000.00')
    await expect(table).toContainText('1,000,000.00')
    await expect(table).toContainText('+200,000.00')
    await p.getByText('审批时间线', { exact: true }).click()
    await expect(p.getByText('V2 · 审核通过', { exact: true })).toBeVisible()
    await expect(p.getByText('V1 · 确认发布', { exact: true })).toBeVisible()
    for (const theme of ['light', 'dark']) {
      await useTheme(p, theme)
      await expect(table).toBeVisible()
      await expect(table).toContainText('+200,000.00')
      expect(
        await p.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1),
      ).toBe(true)
      for (const field of ['查找月度计划', '对照已发布版本']) {
        const delta = await p.getByLabel(field, { exact: true }).evaluate(async (el) => {
          // 切换主题时文字立即变色，等控件背景的过渡结束后再检查最终对比度。
          const transitions = el.getAnimations().filter((a) => a instanceof CSSTransition)
          await Promise.all(transitions.map((a) => a.finished.catch(() => undefined)))
          const style = getComputedStyle(el)
          const brightness = (color: string) =>
            (color.match(/[0-9.]+/g) ?? [])
              .slice(0, 3)
              .reduce((total, part) => total + Number(part), 0) / 3
          return brightness(style.color) - brightness(style.backgroundColor)
        })
        if (theme === 'dark') expect(delta).toBeGreaterThan(100)
        else expect(delta).toBeLessThan(-100)
      }
      await p.screenshot({ path: 'cucumber-report/goal-versions-' + theme + '.png' })
    }
  },
)
