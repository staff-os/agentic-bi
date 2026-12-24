import { describe, expect, it } from 'vitest'
import {
  additivityLabel,
  caliberSourceLabel,
  compareLabel,
  fieldRoleMeta,
  mergeStepLineages,
  renderPreviewSql,
} from './lineage'
import type { StepLineage } from './types'

describe('lineage helpers', () => {
  it('substitutes ? placeholders while ignoring question marks inside string literals', () => {
    const sql =
      "SELECT SUM(pay_amount) FROM fct_trade_di WHERE note <> 'why?' AND dt BETWEEN ? AND ? AND area = ? AND limit_n = ?"
    expect(renderPreviewSql(sql, ['2026-12-07', '2026-12-13', "O'Brien", '10'])).toBe(
      "SELECT SUM(pay_amount) FROM fct_trade_di WHERE note <> 'why?' AND dt BETWEEN '2026-12-07' AND '2026-12-13' AND area = 'O''Brien' AND limit_n = 10",
    )
  })

  it('returns original SQL when no parameters are provided', () => {
    const sql = 'SELECT 1'
    expect(renderPreviewSql(sql, [])).toBe(sql)
    expect(renderPreviewSql(sql)).toBe(sql)
  })

  it('merges and deduplicates slow-path step lineages', () => {
    const steps: StepLineage[] = [
      {
        nodeId: 'confirm',
        title: '确认 GMV 变化',
        tool: 'metric_change',
        lineage: {
          calibers: ['gmv@v2'],
          datasets: ['ds_trade'],
          unverified: false,
          modelVersion: 3,
          resolvedTime: { start: '2026-12-07', end: '2026-12-13' },
          metrics: [
            {
              key: 'gmv',
              name: 'GMV',
              caliberId: 'gmv@v2',
              version: 2,
              source: 'DEFAULT',
              role: 'PRIMARY',
              dataset: 'ds_trade',
              datasetName: '交易渠道日汇总',
              table: 'fct_trade_di',
              summary: '对交易渠道日汇总的支付金额求和',
              formula: 'SUM(pay_amount)',
              timeField: '统计日期',
              additivity: 'ADDITIVE',
            },
          ],
          fields: [
            {
              role: 'METRIC',
              dataset: 'ds_trade',
              datasetName: '交易渠道日汇总',
              fieldKey: 'pay_amount',
              fieldName: '支付金额',
              table: 'fct_trade_di',
              column: 'pay_amount',
              rule: 'SUM(pay_amount) · GMV (gmv@v2)',
            },
          ],
          rowFilters: ['大区 ∈ {华东}'],
        },
      },
      {
        nodeId: 'drill:channel',
        title: '按渠道拆解',
        tool: 'dimension_drilldown',
        lineage: {
          calibers: ['gmv@v2'],
          datasets: ['ds_trade'],
          unverified: false,
          metrics: [
            {
              key: 'gmv',
              name: 'GMV',
              caliberId: 'gmv@v2',
              version: 2,
              source: 'DEFAULT',
              role: 'PRIMARY',
              dataset: 'ds_trade',
              datasetName: '交易渠道日汇总',
              table: 'fct_trade_di',
              summary: '对交易渠道日汇总的支付金额求和',
              formula: 'SUM(pay_amount)',
              timeField: '统计日期',
              additivity: 'ADDITIVE',
            },
          ],
          fields: [
            {
              role: 'METRIC',
              dataset: 'ds_trade',
              datasetName: '交易渠道日汇总',
              fieldKey: 'pay_amount',
              fieldName: '支付金额',
              table: 'fct_trade_di',
              column: 'pay_amount',
              rule: 'SUM(pay_amount) · GMV (gmv@v2)',
            },
            {
              role: 'DIMENSION',
              dataset: 'ds_trade',
              datasetName: '交易渠道日汇总',
              fieldKey: 'channel',
              fieldName: '渠道',
              table: 'fct_trade_di',
              column: 'channel',
              rule: '分组维度',
            },
          ],
          rowFilters: ['大区 ∈ {华东}'],
        },
      },
    ]

    const merged = mergeStepLineages(steps)
    expect(merged).not.toBeNull()
    expect(merged?.calibers).toEqual(['gmv@v2'])
    expect(merged?.datasets).toEqual(['ds_trade'])
    expect(merged?.metrics).toHaveLength(1)
    expect(merged?.fields).toHaveLength(2)
    expect(merged?.rowFilters).toEqual(['大区 ∈ {华东}'])
    expect(merged?.modelVersion).toBe(3)
    expect(merged?.resolvedTime?.start).toBe('2026-12-07')
  })

  it('maps labels for compare periods, caliber sources, additivity, and field roles', () => {
    expect(compareLabel('wow')).toBe('周环比')
    expect(compareLabel('pop')).toBe('环比上期')
    expect(caliberSourceLabel('PERSONAL')).toBe('个人口径')
    expect(additivityLabel('SEMI_ADDITIVE')).toBe('半可加')
    expect(fieldRoleMeta('METRIC')).toEqual({ label: '指标度量', tone: 'teal' })
    expect(fieldRoleMeta('ROW_POLICY')).toEqual({ label: '行级权限', tone: 'policy' })
  })
})
