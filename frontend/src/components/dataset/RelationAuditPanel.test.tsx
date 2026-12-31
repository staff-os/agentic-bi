import { renderToStaticMarkup } from 'react-dom/server'
import { expect, it } from 'vitest'
import type { RelationAudit } from '../../lib/dataset'
import { RelationResults } from './RelationAuditPanel'

const audit: RelationAudit = {
  alias: 'r',
  status: 'PASSED',
  beforeRows: 3,
  afterRows: 3,
  unmatchedRows: 0,
  nullRows: 0,
  multipleRows: 0,
  duplicateGroups: 0,
  totals: [{ metric: 'total', before: '9007199254740993.01', after: '9007199254740993.01' }],
  reason: '',
}

function summary(item: RelationAudit) {
  const el = document.createElement('div')
  el.innerHTML = renderToStaticMarkup(<RelationResults results={[item]} />)
  return el.textContent
}

it('只展示本轮可核实的计数，保留高精度和无主键提示', () => {
  expect(summary(audit)).toContain('9007199254740993.01 → 9007199254740993.01')
  expect(summary(audit)).toContain('未核实身份数')
  const unknown = summary({ ...audit, status: 'UNKNOWN', reason: '核验超时' })
  expect(unknown).toContain('核验超时')
  expect(unknown).not.toContain('行数')
  expect(unknown).not.toContain('合计')
})

it('重复匹配与空键独立呈现，不把缺失值改成零', () => {
  const text = summary({
    ...audit,
    status: 'FAILED',
    nullRows: 1,
    unmatchedRows: 2,
    multipleRows: 1,
    totals: [{ metric: 'total', before: '0', after: null }],
  })
  expect(text).toContain('未通过')
  expect(text).toContain('未匹配 2 行（含空键 1 行）')
  expect(text).toContain('多次匹配 1 行')
  expect(text).toContain('0 → 无值')
})
