import { When } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { openMetricPreview } from './metrics.steps.ts'
import { openTab, useTheme } from './session.steps.ts'

When(
  'I explore the semantic catalog and the time series in {string}',
  { timeout: 90000 },
  async function (this: BiWorld, theme: string) {
    const page = this.page
    const errors: string[] = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text())
    })
    const btn = (name: string) => page.getByRole('button', { name, exact: true })
    if (theme === 'dark') await useTheme(page, theme)
    await openTab(this, '指标目录')
    await btn('语义检索').click()
    const discovery = page.waitForResponse((r) => {
      const url = new URL(r.url())
      return url.pathname.endsWith('/semantic/discover') && url.searchParams.get('q') === '下单笔数'
    })
    await page.getByLabel('搜索指标').fill('下单笔数')
    const grid = page.getByRole('table', { name: '指标', exact: true })
    // 上一场景可能已发布引用订单数的复合指标。首项须与服务端一致，定义现在显示在预览中。
    const { items } = (await (await discovery).json()) as { items: { name: string }[] }
    expect(items.length).toBeGreaterThan(0)
    await expect(grid.getByRole('button').first()).toHaveAccessibleName(items[0].name)
    await expect(page.getByRole('region', { name: '指标预览' })).toContainText('订单数')
    await expect(grid.getByRole('button', { name: '订单数', exact: true })).toBeVisible()
    if (process.env.E2E_BI_GRAPH === '1')
      await expect(page.getByText(/按相关度显示/)).toContainText('pgvector')
    await btn('更多目录操作').click()
    await page.getByRole('menuitem', { name: '通过 MCP 连接外部助手' }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByText(/\/api\/v1\/mcp/)).toBeVisible()
    await dialog.getByRole('button', { name: '关闭弹窗' }).click()
    await expect(dialog).toBeHidden()
    await page.screenshot({ path: 'cucumber-report/' + theme + '-search.png' })
    await openMetricPreview(this, '订单数')
    await page.getByRole('tab', { name: '关系图谱' }).click()
    const graph = page.getByRole('region', { name: '指标关系图谱' })
    if (process.env.E2E_BI_GRAPH === '1')
      await expect(graph).toContainText('Neo4j', { timeout: 30000 })
    await graph.getByRole('button', { name: /取自/ }).first().click()
    await expect(graph.getByRole('button', { name: 'GMV', exact: true })).toBeVisible()
    await graph.scrollIntoViewIfNeeded()
    await page.screenshot({ path: 'cucumber-report/' + theme + '-graph.png' })
    await graph.getByRole('button', { name: 'GMV', exact: true }).click()
    await expect(page.getByRole('heading', { level: 2 })).toContainText('GMV')
    await openTab(this, '分析')
    await btn('+ 新建分析').click()
    await btn('添加指标 GMV').click()
    await page.getByText('时序预测与异常检测', { exact: true }).click()
    await page.getByLabel('预测粒度').selectOption('day')
    await page.getByLabel('历史期数').fill('56')
    await page.getByLabel('预测期数').fill('5')
    await btn('开始预测').click()
    const panel = page.getByRole('region', { name: '预测结果' })
    await expect(panel.getByRole('table', { name: '预测明细' }).locator('tbody tr')).toHaveCount(
      5,
      { timeout: 25000 },
    )
    await expect(panel).toContainText('前后两段均值检验')
    const slider = page.getByRole('slider', { name: '查看预测时间点' })
    await slider.press('Home')
    await expect(slider).toHaveValue('0')
    await slider.press('End')
    await expect(slider).toHaveValue('60')
    await page.setViewportSize({ width: 1480, height: 1590 })
    await panel.scrollIntoViewIfNeeded()
    await panel.screenshot({ path: 'cucumber-report/' + theme + '-prediction.png' })
    expect(errors).toEqual([])
  },
)
