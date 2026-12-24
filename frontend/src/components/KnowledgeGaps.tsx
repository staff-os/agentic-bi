import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import { formatTime } from '../lib/datasource'
import {
  eligible,
  formatDifferenceEntry,
  labels,
  reasons,
  type Gaps,
  type QueryDifferencePattern,
} from '../lib/learning'
import type { Proposal } from '../lib/hints'

export function KnowledgeGaps({ onOpen }: { onOpen: (p: Proposal) => Promise<void> }) {
  const [data, set] = useState<Gaps>()
  const [diffPatterns, setDiffPatterns] = useState<QueryDifferencePattern[]>([])
  const [error, fail] = useState('')
  const [busy, working] = useState(false)
  const loadAll = async () => {
    const [gaps, patterns] = await Promise.all([
      api.learning.list(),
      api.learning.listQueryDifferences(90, 30).catch(() => [] as QueryDifferencePattern[]),
    ])
    set(gaps)
    setDiffPatterns(patterns)
  }
  useEffect(() => {
    let current = true
    Promise.all([
      api.learning.list(),
      api.learning.listQueryDifferences(90, 30).catch(() => [] as QueryDifferencePattern[]),
    ]).then(
      ([rows, patterns]) => {
        if (current) {
          set(rows)
          setDiffPatterns(patterns)
        }
      },
      (e: Error) => {
        if (current) fail(e.message)
      },
    )
    return () => {
      current = false
    }
  }, [])
  const act = async (fn: () => Promise<void>) => {
    if (busy) return
    working(true)
    fail('')
    try {
      await fn()
    } catch (e) {
      fail((e as Error).message)
    } finally {
      working(false)
    }
  }
  return (
    <section aria-label="知识缺口列表" className="flex min-w-0 flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <strong className="text-sm">待核实的业务词义</strong>
          <p className="mt-1 mb-0 text-xs leading-relaxed text-muted">
            近 90
            天按会话去重。重复澄清或指标差评需有明确纠正，才能生成候选。采纳后仍需回放和另一人审批。
          </p>
        </div>
        <Button size="sm" variant="secondary" isDisabled={busy} onPress={() => void act(loadAll)}>
          刷新缺口
        </Button>
      </div>
      {error && (
        <p className="m-0 text-sm text-danger" role="alert">
          {error}
        </p>
      )}
      {data?.truncated && (
        <p role="status" className="text-xs text-muted">
          信号较多，本次只检查最近 5000 条。
        </p>
      )}
      {data && !data.items.length && (
        <p className="m-0 rounded-xl bg-surface-secondary px-4 py-3 text-sm text-muted">
          暂无新的知识缺口。已发布的证据不会被重复处理。
        </p>
      )}
      {!error && !data && <p role="status">正在汇总信号…</p>}
      {data?.items.map((g) => (
        <article
          key={g.id}
          aria-label={g.phrase || reasons[g.category]}
          className="min-w-0 border-b border-separator pb-4 text-sm"
        >
          <div className="flex flex-wrap items-start justify-between gap-2">
            <div className="min-w-0 break-words">
              <strong>
                {g.phrase ? g.phrase + ' → ' + g.metricName : (reasons[g.category] ?? '待核实反馈')}
              </strong>{' '}
              · {labels[g.state]}
              <p className="my-1 text-xs text-muted">
                <span className="bi-num">
                  {g.sessions} 个会话 · 澄清 {g.clarifications} · 差评 {g.complaints} · 纠正{' '}
                  {g.corrections}
                </span>
              </p>
            </div>
            {eligible(g) && (
              <Button
                size="sm"
                variant="primary"
                isDisabled={busy}
                onPress={() =>
                  void act(async () => onOpen(await api.learning.adopt(g.id, data.base)))
                }
              >
                采纳为草稿
              </Button>
            )}
            {g.proposalId && (
              <Button
                size="sm"
                variant="secondary"
                isDisabled={busy}
                onPress={() => void act(async () => onOpen(await api.hints.detail(g.proposalId)))}
              >
                查看关联提案
              </Button>
            )}
          </div>
          <p className="my-1 leading-relaxed">{g.explanation}</p>
          {g.suggestion && (
            <div className="mt-2 rounded-xl bg-surface-secondary px-4 py-3 text-xs leading-relaxed">
              <div>建议定义 · {g.suggestion.definition}</div>
              <div>正例 · {g.suggestion.positive.join(' / ')}</div>
              <div>反例 · {g.suggestion.negative.join(' / ')}</div>
              <div className="mt-1 text-muted">
                请先核实短语已脱敏、指标和正反例符合实际业务。自动提案要求通过数增加且无退化。
              </div>
            </div>
          )}
        </article>
      ))}
      <section
        aria-label="高频查询编辑差异"
        className="mt-2 flex min-w-0 flex-col gap-3 border-t border-separator pt-4"
      >
        <div>
          <strong className="text-sm">高频查询编辑差异（飞轮反馈）</strong>
          <p className="mt-1 mb-0 text-xs leading-relaxed text-muted">
            统计用户在「在分析中打开」后手工调整指标、维度或过滤条件的结构化模式（不含问句原文与敏感过滤值），辅助沉淀口径内置规则。
          </p>
        </div>
        {diffPatterns.length === 0 ? (
          <p className="m-0 rounded-xl bg-surface-secondary px-4 py-3 text-xs text-muted">
            近 90 天暂无高频查询编辑差异记录。
          </p>
        ) : (
          <div className="overflow-x-auto">
            <table aria-label="查询编辑差异模式" className="bi-table">
              <thead>
                <tr>
                  <th>数据集</th>
                  <th>结构化编辑内容</th>
                  <th>出现次数 / 人数</th>
                  <th>最近记录</th>
                </tr>
              </thead>
              <tbody>
                {diffPatterns.map((p) => (
                  <tr key={p.signature}>
                    <td className="mono">{p.datasetKey}</td>
                    <td className="text-xs">
                      {p.changes.map((c, idx) => (
                        <div key={`${p.signature}-${idx}`}>{formatDifferenceEntry(c)}</div>
                      ))}
                    </td>
                    <td className="bi-num">
                      {p.occurrences} 次 / {p.distinctUsers} 人
                    </td>
                    <td className="text-xs text-muted">{formatTime(p.latestAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </section>
  )
}
