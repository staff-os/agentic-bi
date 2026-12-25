import { When, Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { useTheme } from './session.steps.ts'

const errors = new WeakMap<BiWorld, string[]>()

When('I check business suggestions in {string}', async function (this: BiWorld, theme: string) {
  const issues: string[] = []
  errors.set(this, issues)
  this.page.on('pageerror', (error) => issues.push(error.message))
  this.page.on('console', (message) => {
    if (message.type() === 'error') issues.push(message.text())
  })
  if (theme === 'dark') await useTheme(this.page, theme)
})

Then('I can confirm the refund amount with its date definition', async function (this: BiWorld) {
  const card = this.page.getByRole('region', { name: '需要澄清' }).last()
  await expect(card).toContainText('按发起退款日期')
  await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
  const option = card.getByRole('button', { name: '退款金额', exact: true })
  await expect(option).toBeVisible()
  await expect(card).toBeInViewport()
  expect(await card.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
  await option.click()
})

Then(
  'the question asks for a comparison scope without offering an amount',
  async function (this: BiWorld) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText('比较范围')
    await expect(card.getByRole('button')).toHaveCount(0)
    await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
    await expect(card).toBeInViewport()
    expect(await card.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    expect(errors.get(this)).toEqual([])
  },
)

Then(
  'the assistant asks for details without suggesting paid orders',
  async function (this: BiWorld) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText('统计的对象')
    await expect(card.getByRole('button')).toHaveCount(0)
    await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
  },
)

Then(
  'I confirm the conversion ratio after reading its denominator',
  async function (this: BiWorld) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText('支付用户数除以访问用户数')
    await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
    await card.getByRole('button', { name: '支付转化率', exact: true }).click()
  },
)

Then(
  'the vector clarification proposes {string} for {string}',
  async function (this: BiWorld, rewritten: string, metric: string) {
    const card = this.page.getByRole('region', { name: '需要澄清' }).last()
    await expect(card).toContainText('按「' + rewritten + '」查询吗')
    await expect(this.page.getByRole('region', { name: '回答' })).toHaveCount(0)
    await card.getByRole('button', { name: metric, exact: true }).click()
  },
)
