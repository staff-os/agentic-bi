import { renderToStaticMarkup } from 'react-dom/server'
import { expect, it } from 'vitest'
import {
  extractArtifact,
  ResearchArtifactPane,
  type ArtifactSnapshot,
} from './ResearchArtifactPane'

function display(conclusion: string, patch: Partial<ArtifactSnapshot> = {}) {
  const report = { title: '经营简报', conclusion, claims: [] }
  const event = { type: 'report', sessionId: 's', seq: 1, at: '', payload: { report } }
  const snapshot = extractArtifact(
    { user: null, replies: [event], status: 'done', steps: [], at: '' },
    0,
    {},
  )
  if (!snapshot) throw new Error('缺少研报')
  const root = document.createElement('div')
  root.innerHTML = renderToStaticMarkup(
    <ResearchArtifactPane
      snapshot={{ ...snapshot, ...patch }}
      datasetNames={new Map()}
      onClose={() => {}}
    />,
  )
  return root
}

it.each(['上周支付转化率为 7.39%，对比期 7.50%，周环比 -0.11 个百分点', '净利 -1,234.56万元'])(
  '保留研报原文，不从叙述推断指标卡 %s',
  (text) => {
    const root = display(text)
    expect(root.querySelector('.bi-callout-stripe p')?.textContent).toBe(text)
    expect(root.textContent).not.toMatch(/关键变动幅度|核心观测指标|研报口径核验值/)
  },
)

it('按结构化指标和对比列展示汇总值', () => {
  const root = display('上周支付转化率为 7.39%', {
    result: {
      status: 'ok',
      columns: [
        { name: 'rate', role: 'metric', label: '支付转化率', format: 'percent' },
        { name: 'rate_diff', role: 'compare', label: '周环比', format: 'percent' },
      ],
      rows: [{ rate: 0.05 }],
      total: { rate: 0.0739, rate_diff: -0.0011 },
      rowCount: 1,
      resultId: 'r',
      truncated: false,
      warnings: [],
      lineage: { datasets: [], calibers: [], unverified: false },
    },
  })
  expect(root.textContent).toContain('支付转化率7.39%汇总值')
  expect(root.textContent).toContain('周环比-0.11pp汇总值')
})

it('仍按审查记录或已完成步骤显示核验与进度', () => {
  const reviewed = display('复核完成', {
    review: { verdict: 'PASS', checkedFigures: 3, credibility: 'HIGH', issues: [] },
  })
  expect(reviewed.textContent).toContain('隔离审查核验3 处通过')
  const plan = display('分析完成', {
    nodes: [
      {
        id: 'a',
        title: '取数',
        tool: 'query',
        dependsOn: [],
        status: 'DONE',
        summary: null,
        error: null,
      },
    ],
  })
  expect(plan.textContent).toContain('归因步骤进度1 / 1')
})
