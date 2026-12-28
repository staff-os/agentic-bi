import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

async function choose(w: BiWorld, name: string) {
  const button = w.page
    .getByRole('navigation', { name: '诊断范围' })
    .getByRole('button', { name, exact: true })
  await button.click()
  await expect(button).toHaveAttribute('aria-current', 'page')
}

Then(
  'I can inspect resource use and check release evidence locally',
  async function (this: BiWorld) {
    const p = this.page
    await choose(this, '查询资源')
    await expect(p.getByLabel('统计时段')).toHaveCount(0)
    await expect(p.getByRole('table', { name: '查询资源用量' })).toContainText('语义查询')
    await expect(p.getByRole('table', { name: '近期查询任务' })).toContainText('已完成')
    await p.screenshot({ path: 'cucumber-report/p2-queue.png' })
    await choose(this, '发布对照')
    await p.getByLabel('统计时段').selectOption('72')
    await expect(p.getByRole('table', { name: '发布批次对照' })).toContainText('服务端 P95')
    await p.getByLabel('对照路径').selectOption('standard')
    await expect(p.getByRole('region', { name: '自动化准入状态' })).toContainText('自动选数据集')
    const uploads: string[] = []
    p.on('request', (req) => {
      if (req.method() !== 'GET' && req.url().includes('/api/v1/')) uploads.push(req.method())
    })
    const file = p.getByLabel('选择发布对照摘要')
    await file.setInputFiles({
      name: 'bad.json',
      mimeType: 'application/json',
      buffer: Buffer.from('{}'),
    })
    await expect(p.getByRole('alert')).toContainText('无法核验')
    const report = process.env.E2E_RELEASE_REPORT
    if (report) {
      await file.setInputFiles(report)
      await expect(p.getByRole('table', { name: '冻结检查点结果' })).toContainText('回滚')
      await expect(p.getByRole('region', { name: '冻结任务对照' })).toContainText(
        '本次演练未发现回退',
      )
      await expect(p.getByRole('region', { name: '冻结任务对照' })).toContainText(
        '当前实例与对照制品摘要匹配',
      )
    }
    await p.screenshot({ path: 'cucumber-report/p2-release.png' })
    expect(uploads).toEqual([])
  },
)

Then('I can enable and disable the isolated tenant budget', async function (this: BiWorld) {
  const p = this.page
  await choose(this, '成本预算')
  const view = p.getByRole('region', { name: '模型成本预算' })
  await expect(view).toContainText('未启用')
  const edit = view.getByRole('button', { name: '调整预算' })
  await edit.click()
  const dialog = p.getByRole('dialog', { name: '调整预算' })
  await dialog.getByLabel('启用月度预算').check()
  await dialog.getByLabel('每月上限（元）').fill('12.5')
  await dialog.getByLabel('预算不足时允许规则解析').check()
  await dialog.getByRole('button', { name: '保存预算' }).click()
  await expect(view).toContainText('允许回退本地规则')
  await expect(view).toContainText('12.50')
  await p.screenshot({ path: 'cucumber-report/p2-budget.png' })
  await edit.click()
  await dialog.getByLabel('启用月度预算').uncheck()
  await dialog.getByRole('button', { name: '保存预算' }).click()
  await expect(view).toContainText('未启用')
  await expect(view).toContainText('未授权预算回退')
})

Then('the runtime controls fit a narrow dark workspace', async function (this: BiWorld) {
  const p = this.page
  await useTheme(p, 'dark')
  await p.setViewportSize({ width: 390, height: 844 })
  for (const [name, label] of [
    ['发布对照', '线上版本表现'],
    ['查询资源', '查询资源与排队'],
    ['成本预算', '模型成本预算'],
  ] as const) {
    await choose(this, name)
    await expect(p.getByRole('region', { name: label })).toBeVisible()
    const area = p.getByRole('main', { name: '运行诊断' })
    expect(await area.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  }
  await p.screenshot({ path: 'cucumber-report/p2-mobile.png' })
})
