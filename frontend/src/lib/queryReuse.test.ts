import { describe, expect, it } from 'vitest'
import { alertFromAnswer, canAlertOn } from './alertFromAnswer'
import {
  formError,
  formToWidget,
  widgetFromAnswer,
  widgetToForm,
  type SemanticQuery,
} from './dashboard'
import { alertFromWidget } from './monitor'
import type { Catalog } from './types'

const plain: SemanticQuery = {
  version: 'semq/v1',
  metrics: [{ metric: 'records' }],
  dimensions: [],
  time: { range: { relative: 'last_week' } },
}
const average: SemanticQuery = {
  ...plain,
  metrics: [{ metric: 'records', projection: { operation: 'average', field: 'duration' } }],
}
const priced: SemanticQuery = {
  ...plain,
  metrics: [
    { metric: 'mass', projection: { operation: 'row_cost', field: 'fee', value: 'price' } },
  ],
}
const weighted: SemanticQuery = {
  ...plain,
  metrics: [
    { metric: 'mass', projection: { operation: 'weighted_price', field: 'fee', value: 'price' } },
  ],
}
const subset: SemanticQuery = {
  ...plain,
  metrics: [
    { metric: 'records', projection: { operation: 'subset', field: 'region', value: '北区' } },
    { metric: 'records' },
  ],
  derived: [{ name: 'fraction', expr: 'ratio(projected_measure, records)' }],
}
const all: SemanticQuery = {
  ...plain,
  time: { range: { relative: 'all_records' } },
  filters: { field: 'state', op: 'eq', value: '处理中' },
}
const fixed: SemanticQuery = {
  ...plain,
  time: { range: { start: '2025-01-01', end: '2025-01-31' } },
}
const comparison: SemanticQuery = {
  ...plain,
  filters: { and: [{ field: 'collected', op: 'lt_field', value: 'planned' }] },
}
const scaled: SemanticQuery = {
  ...plain,
  metrics: [{ metric: 'accepted' }, { metric: 'planned' }],
  derived: [{ name: 'per_quantity', expr: 'accepted * 10.0 / planned' }],
}
describe('reuse of answers with non-editable definitions', () => {
  it('prevents KPI and goal shortcuts from reinterpreting restricted answers', () => {
    for (const query of [average, all, fixed, subset, priced, weighted]) {
      const widget = widgetFromAnswer(query, undefined, '示例')
      expect(() => alertFromWidget({ ...widget, kind: 'kpi' }, 'alice')).toThrow(/告警/)
    }
    const base = widgetFromAnswer(plain, undefined, '示例')
    expect(() =>
      alertFromWidget({ ...base, kind: 'goalProgress', query: undefined }, 'alice'),
    ).toThrow(/告警/)
  })
  it.each([average, subset, all, comparison, scaled, priced, weighted])(
    'does not create a fallback alert for %#',
    (q) => {
      expect(canAlertOn(q)).toBe(false)
      expect(() =>
        alertFromAnswer(q, { metrics: [], dimensions: [] } as unknown as Catalog, [], 'alice'),
      ).toThrow(/告警/)
    },
  )
  it.each([
    average,
    subset,
    all,
    fixed,
    comparison,
    scaled,
    priced,
    weighted,
    { ...plain, metrics: [{ metric: 'records', caliber: 'records@v1' }] },
  ])('keeps query and ordering when renaming %#', (q) => {
    const widget = widgetFromAnswer(q, undefined, '原题')
    const form = widgetToForm(widget)
    expect(formError(form)).toBeNull()
    const edited = formToWidget({ ...form, title: '新标题' }, 'saved')
    expect(edited).toEqual({ ...widget, id: 'saved', title: '新标题' })
  })
  it('does not follow a dashboard period for fixed dates or current-state counts', () => {
    for (const q of [fixed, all]) expect(widgetFromAnswer(q, undefined, '').followTime).toBe(false)
    expect(widgetFromAnswer(plain, undefined, '').followTime).toBe(true)
  })

  it('preserves filters, calendar, time and explicit ordering even for unrecognized extensions', () => {
    const raw: SemanticQuery = {
      ...fixed,
      dataset: 'visits',
      time: { ...fixed.time, calendar: 'fiscal' },
      filters: {
        and: [
          { field: 'type', op: 'eq', value: 'A' },
          { field: 'score', op: 'gt', value: 1 },
        ],
      },
      order_by: [
        { field: 'records', desc: true },
        { field: 'type', desc: false },
      ],
      limit: 7,
    }
    const w = widgetFromAnswer(raw, undefined, '原始')
    const form = widgetToForm(w)
    expect(form.preserved).toBeDefined()
    expect(
      formToWidget(
        { ...form, metrics: ['other'], time: 'last_week', conditions: [], followTime: true },
        w.id,
      ),
    ).toEqual(w)
  })
})
