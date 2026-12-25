import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

Then('I inspect the field graph in {string}', async function (this: BiWorld, entry: string) {
  const { page } = this
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text())
  })
  await page.setViewportSize({ width: 1440, height: 1000 })
  if (entry === 'analysis') await useTheme(page, 'dark')
  await page
    .getByRole(entry === 'chat' ? 'tab' : 'button', { name: '口径溯源', exact: true })
    .click()
  const region = page.getByRole('region', { name: '取数字段溯源' })
  const graph = region.getByRole('region', { name: '字段血缘图' })
  await expect(graph).toContainText('GMV')
  await expect(graph).not.toContainText('fct_trade_di')
  const technical = region.getByRole('button', { name: '技术模式' })
  if (entry === 'analysis') {
    await technical.click()
    await expect(graph).toContainText('dim_region')
  } else {
    await expect(technical).toHaveCount(0)
    await expect(graph).toContainText('行级权限')
  }
  const area = graph.getByRole('button', { name: /^大区，/ }).first()
  await area.click()
  await expect(region.getByRole('group', { name: '下游影响' })).toBeVisible()
  await expect(area).toHaveAttribute('aria-pressed', 'true')
  await expect(graph.locator('path[stroke="var(--bi-teal)"]')).not.toHaveCount(0)
  if (entry === 'analysis') await expect(region).toContainText('JOIN')
  await region.screenshot({ path: 'cucumber-report/lineage-' + entry + '.png' })
  await region.getByRole('button', { name: '全屏' }).click()
  const dialog = page.getByRole('dialog', { name: '字段溯源' })
  await expect(dialog).toBeVisible()
  expect(await dialog.evaluate((el) => el.clientWidth)).toBeGreaterThan(1400)
  await dialog.getByRole('button', { name: '明细表' }).click()
  await expect(dialog.getByRole('table', { name: '取数字段明细' })).toContainText('大区')
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  expect(errors).toEqual([])
})

Then('I can trace a single attribution step', async function (this: BiWorld) {
  const { page } = this
  await page.setViewportSize({ width: 1440, height: 1000 })
  await page.getByRole('tab', { name: '口径溯源' }).click()
  const steps = page.getByRole('region', { name: '分步取数链路' })
  const step = steps.getByRole('button', { name: /[1-9]\d* 字段/ }).first()
  await step.click()
  await expect(step).toHaveAttribute('aria-expanded', 'true')
  const graph = steps.getByRole('region', { name: '字段血缘图' })
  await expect(graph).toContainText('GMV')
  await expect(graph).not.toContainText('fct_trade_di')
  await step.click()
  await expect(graph).toHaveCount(0)
})
