import { Then } from '@cucumber/cucumber'
import { expect } from '@playwright/test'
import type { BiWorld } from '../support/world.ts'
import { send, signedIn } from './dashboard.steps.ts'

Then(
  'a new daily quality check changes the cached weekly answer without exposing its key',
  async function (this: BiWorld) {
    const panel = this.page.getByRole('region', { name: '数据质量' })
    const owner = await signedIn('sam')
    const reader = await signedIn('alice')
    const path = '/api/v1/quality/datasets/ds_trade'
    const query = () =>
      send<{ cached: boolean; quality: Record<string, unknown> }>(
        reader.api,
        reader.token,
        'post',
        '/api/v1/query',
        {
          version: 'semq/v1',
          metrics: ['gmv'],
          time: { range: { start: '2026-12-08', end: '2026-12-14' } },
        },
      )
    try {
      const before = await send<{ rule: { enabled: boolean; keys: string[] } }>(
        owner.api,
        owner.token,
        'get',
        path,
      )
      expect(before.rule.enabled).toBe(false)
      expect((await query()).quality.outcome).toBe('UNCHECKED')
      try {
        await panel.getByLabel('自动检查数据质量').check()
        if (!before.rule.keys.includes('channel')) {
          await panel.getByLabel('添加主键字段').selectOption('channel')
        }
        await panel.getByRole('button', { name: '保存检查项' }).click()
        await expect(panel.getByRole('status')).toHaveText('已保存并检查。')
        await expect(panel.getByRole('table', { name: '质量检查结果' })).toContainText('组主键重复')
        const answer = await query()
        expect(answer.cached).toBe(true)
        expect(answer.quality).toMatchObject({
          outcome: 'FAIL',
          coverage: 'PARTIAL',
          checkedDays: 1,
          requestedDays: 7,
          lastCheckedDay: '2026-12-14',
          decision: 'NOTICE',
        })
        expect(JSON.stringify(answer.quality)).not.toContain('channel')
      } finally {
        await send(owner.api, owner.token, 'put', path, before.rule)
      }
      expect((await query()).quality.outcome).toBe('UNCHECKED')
    } finally {
      await owner.api.dispose()
      await reader.api.dispose()
    }
  },
)
