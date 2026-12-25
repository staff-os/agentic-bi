import { Button } from '@heroui/react'
import { FileCode2 } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { DatasetSpec } from '../../lib/dataset'
import {
  adoptionSummary,
  countExtractedRules,
  formatDriftSummary,
  formatFilterRule,
  formatMetricRule,
  noRules,
  suggestedRules,
  type RuleDriftReport,
  type RuleSelection,
  type RuleSuggestionResponse,
} from '../../lib/modelAdvice'
import { Field } from '../Field'
import type { EditorContext } from './DatasetEditor'

type Kind = keyof RuleSelection

/** 从生产 SQL 抽取规则，勾选后加入当前草稿。 */
export function RuleSuggestions({
  ctx,
  sql,
  onSql,
  disabled,
  onAdopted,
}: {
  ctx: EditorContext
  /** 参考 SQL，关闭对话框后保留。 */
  sql: string
  onSql: (sql: string) => void
  disabled: boolean
  onAdopted: (before: DatasetSpec, after: DatasetSpec) => void
}) {
  const { draft, datasetKey, view } = ctx
  const [result, setResult] = useState<RuleSuggestionResponse>()
  const [picked, choose] = useState<RuleSelection>(noRules)
  const [drift, setDrift] = useState<RuleDriftReport>()
  const [status, setStatus] = useState('')
  const [notes, setNotes] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const live = useRef(true)

  useEffect(() => {
    live.current = true
    api.datasets.checkRuleDrift(datasetKey).then(
      (report) => {
        if (live.current) setDrift(report)
      },
      () => undefined,
    )
    return () => {
      live.current = false
    }
  }, [datasetKey])

  const run = async (action: () => Promise<void>) => {
    setBusy(true)
    setError('')
    setStatus('')
    setNotes([])
    try {
      await action()
      const report = await api.datasets
        .checkRuleDrift(datasetKey, sql.trim())
        .catch(() => undefined)
      if (live.current && report) setDrift(report)
    } catch (e) {
      if (live.current) setError((e as Error).message)
    } finally {
      if (live.current) setBusy(false)
    }
  }
  const extract = () => {
    if (!sql.trim()) {
      setError('请输入只读参考 SQL')
      return
    }
    void run(async () => {
      const next = await api.datasets.extractRules(datasetKey, sql.trim(), 'reference_sql')
      if (!live.current) return
      setResult(next)
      choose(suggestedRules(next.rules))
    })
  }
  const adopt = () => {
    if (!result) return
    void run(async () => {
      const res = await api.datasets.adoptRules(
        datasetKey,
        draft,
        sql.trim(),
        result.sourceReference,
        picked,
      )
      if (!live.current) return
      onAdopted(draft, res.draft)
      setStatus(adoptionSummary(res))
      setNotes(res.notes)
    })
  }

  const off = busy || disabled
  const option = (kind: Kind, id: string, label: React.ReactNode) => (
    <div className="bi-choice-group">
      <label className="bi-choice min-w-0 break-words">
        <input
          type="checkbox"
          disabled={off}
          checked={picked[kind].includes(id)}
          onChange={(e) =>
            choose({
              ...picked,
              [kind]: e.target.checked
                ? [...picked[kind], id]
                : picked[kind].filter((x) => x !== id),
            })
          }
        />
        <span className="min-w-0">{label}</span>
      </label>
    </div>
  )
  const rules = result?.rules
  const count =
    picked.cases.length + picked.joins.length + picked.metrics.length + picked.filters.length
  // 已发布的指标只能走口径评审。
  const targets = draft.metrics.filter((m) => !view.publishedMetrics.includes(m.key))
  const group = 'm-0 flex min-w-0 flex-col gap-1 border-0 p-0'

  return (
    <details className="border-t border-separator pt-3">
      <summary className="cursor-pointer text-sm font-semibold">
        从生产 SQL 抽取业务规则
        {rules ? ` · 已校验 ${countExtractedRules(rules)} 条` : ''}
      </summary>
      <div className="mt-3 flex flex-col gap-3">
        <Field label="参考只读 SQL" hint="只分析语句结构，不会执行这条 SQL。">
          {(id) => (
            <textarea
              id={id}
              className="bi-input mono w-full"
              rows={4}
              placeholder="粘贴线上只读 SELECT 语句（支持 CASE WHEN、WHERE 过滤、JOIN 与指标聚合）"
              value={sql}
              onChange={(e) => {
                onSql(e.target.value)
                setResult(undefined)
              }}
            />
          )}
        </Field>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span className="text-xs text-muted">
            {result && rules
              ? `源码指纹 ${rules.sourceSqlHash} · 通过 ${countExtractedRules(rules)} 条 · 拦截 ${result.rejected.length} 条`
              : '仅允许引用当前数据源已同步的物理表'}
          </span>
          <Button size="sm" variant="secondary" isDisabled={off} onPress={extract}>
            <FileCode2 className="h-3.5 w-3.5" aria-hidden="true" />
            {busy ? '处理中…' : '静态抽取并校验'}
          </Button>
        </div>
        {error && (
          <p role="alert" className="m-0 text-xs break-words text-danger">
            {error}
          </p>
        )}
        {drift?.hasDrift && (
          <p
            role="status"
            className="m-0 border-l-3 border-danger bg-surface-secondary px-3 py-2 text-xs text-foreground"
          >
            {formatDriftSummary(drift)}
          </p>
        )}
        {status && (
          <div
            role="status"
            className="rounded-lg bg-surface-secondary px-3 py-2 text-xs text-foreground"
          >
            {status}
            {notes.length > 0 && (
              <ul className="mt-1 mb-0 pl-4 text-muted">
                {notes.map((n) => (
                  <li key={n}>{n}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        {rules && (
          <div className="flex min-w-0 flex-col gap-4 rounded-xl bg-surface-secondary px-4 py-3 text-xs">
            {rules.joins.length > 0 && (
              <fieldset className={group}>
                <legend className="p-0 font-semibold">关联（{rules.joins.length}）</legend>
                {rules.joins.map((j) => (
                  <div key={j.nodeFingerprint}>
                    {option(
                      'joins',
                      j.nodeFingerprint,
                      <span className="mono">
                        {j.joinType} {j.leftTable}({j.leftColumns.join(', ')}) = {j.rightTable}(
                        {j.rightColumns.join(', ')})
                      </span>,
                    )}
                  </div>
                ))}
              </fieldset>
            )}
            {rules.caseGroups.length > 0 && (
              <fieldset className={group}>
                <legend className="p-0 font-semibold">
                  CASE WHEN 规则组（{rules.caseGroups.length}）
                </legend>
                {rules.caseGroups.map((g) => (
                  <div key={g.nodeFingerprint + g.targetAlias}>
                    {option(
                      'cases',
                      g.targetAlias,
                      <>
                        <span className="mono">{g.targetAlias}</span>
                        <span className="text-muted">
                          {' '}
                          · {g.branches.length} 个分支
                          {g.elseActionSql ? ` · ELSE ${g.elseActionSql}` : ''}
                        </span>
                      </>,
                    )}
                    {g.branches.map((b) => (
                      <div key={b.branchFingerprint} className="mono pl-6 break-words text-muted">
                        #{b.branchOrder} WHEN {b.conditionSql} THEN {b.actionSql}
                      </div>
                    ))}
                  </div>
                ))}
              </fieldset>
            )}
            {rules.metricFormulas.length > 0 && (
              <fieldset className={group}>
                <legend className="p-0 font-semibold">
                  指标公式（{rules.metricFormulas.length}）
                </legend>
                <p className="m-0 text-muted">
                  采纳时会带上这条 SQL 的全部过滤条件。日期范围除外，由查询时选择。
                </p>
                {rules.metricFormulas.map((m) => (
                  <div key={m.nodeFingerprint + m.targetAlias}>
                    {option(
                      'metrics',
                      m.targetAlias,
                      <span className="mono">{formatMetricRule(m)}</span>,
                    )}
                  </div>
                ))}
              </fieldset>
            )}
            {rules.filters.length > 0 && (
              <fieldset className={group}>
                <legend className="p-0 font-semibold">过滤条件（{rules.filters.length}）</legend>
                <p className="m-0 text-muted">
                  {targets.length
                    ? '也可以单独加入草稿中尚未发布的指标。'
                    : '草稿中没有尚未发布的指标。已发布的指标请在指标目录中修改口径。'}
                </p>
                {targets.length > 0 &&
                  rules.filters.map((f) => (
                    <div key={f.nodeFingerprint}>
                      {option(
                        'filters',
                        f.nodeFingerprint,
                        <span className="mono">{formatFilterRule(f)}</span>,
                      )}
                    </div>
                  ))}
                {!targets.length &&
                  rules.filters.map((f) => (
                    <div key={f.nodeFingerprint} className="mono text-muted">
                      {formatFilterRule(f)}
                    </div>
                  ))}
                {picked.filters.length > 0 && (
                  <div
                    role="group"
                    aria-label="加入到指标"
                    className="mt-1 flex flex-wrap items-center gap-x-4 gap-y-1"
                  >
                    <span>加入到指标</span>
                    {targets.map((m) => (
                      <div key={m.key}>{option('filterMetrics', m.key, m.name)}</div>
                    ))}
                  </div>
                )}
              </fieldset>
            )}
            {rules.skippedReasons.length > 0 && (
              <div className="break-words text-muted">
                跳过说明：{rules.skippedReasons.join('；')}
              </div>
            )}
            {countExtractedRules(rules) > 0 && (
              <div className="flex flex-wrap items-center justify-between gap-2 border-t border-separator pt-3">
                <span className="text-muted">
                  不能等价表达的规则会说明原因。有一条不能采纳时，全部不采纳。
                </span>
                <Button
                  size="sm"
                  variant="primary"
                  isDisabled={
                    off || !count || (picked.filters.length > 0 && !picked.filterMetrics.length)
                  }
                  onPress={adopt}
                >
                  采纳选中规则到草稿（{count}）
                </Button>
              </div>
            )}
          </div>
        )}
      </div>
    </details>
  )
}
